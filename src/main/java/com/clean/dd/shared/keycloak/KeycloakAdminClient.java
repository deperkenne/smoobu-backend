package com.clean.dd.shared.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Crée les comptes des agents dans Keycloak via son API d'administration. */
@Component
@EnableConfigurationProperties(KeycloakAdminProperties.class)
public class KeycloakAdminClient {

	private static final String AGENT_ROLE = "AGENT";

	private RestClient http = RestClient.create();
	private final KeycloakAdminProperties props;
	private String cachedToken;
	private Instant tokenExpiresAt = Instant.EPOCH;
	private String rolesClientUuid;



	public KeycloakAdminClient(KeycloakAdminProperties props) {
		this.props = props;
		this.http = RestClient.builder()          // builder statique, sans bean Spring
			.baseUrl(props.serverUrl())
			.build();
	}

	//public KeycloakAdminClient(KeycloakAdminProperties props) {
	//	this.props = props;
	//}

	/** Crée l'agent dans Keycloak et renvoie son id Keycloak (le "sub"). */
	public String createAgent(String firstName, String lastName, String email) {
		String token = adminToken();
		String userId = createUser(token, firstName, lastName, email);
		try {
			assignClientRole(token, userId, AGENT_ROLE);
			sendInvitation(token, userId);
			return userId;
		} catch (RuntimeException e) {
			deleteUser(token, userId); // pas de compte à moitié créé
			throw e;
		}
	}

	// (1) Token admin : le back-end se connecte avec son compte de service
	private String adminToken() {
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add("grant_type", "client_credentials");
		form.add("client_id", props.adminClientId());
		form.add("client_secret", props.adminClientSecret());
		Map<String, Object> res = http.post()
				.uri(props.serverUrl() + "/realms/{realm}/protocol/openid-connect/token", props.realm())
				.contentType(MediaType.APPLICATION_FORM_URLENCODED)
				.body(form)
				.retrieve()
				.body(new ParameterizedTypeReference<Map<String, Object>>() {});
		return (String) res.get("access_token");
	}

	// (2) Création de l'utilisateur
	private String createUser(String token, String firstName, String lastName, String email) {
		Map<String, Object> user = Map.of(
				"username", email,
				"email", email,
				"firstName", firstName,
				"lastName", lastName,
				"enabled", true,
				"emailVerified", false);
		try {
			ResponseEntity<Void> res = authed(token).post()
					.uri(admin("/users"), props.realm())
					.contentType(MediaType.APPLICATION_JSON)
					.body(user)
					.retrieve()
					.toBodilessEntity();
			// Keycloak renvoie 201 + Location: .../users/{id}
			String path = res.getHeaders().getLocation().getPath();
			return path.substring(path.lastIndexOf('/') + 1);
		} catch (HttpClientErrorException.Conflict e) {
			throw new EmailAlreadyUsedException(email); // -> 409 dans @RestControllerAdvice
		}
	}

	// (3) Rôle du client rolesClientId (ex. order-management-app) attribué à l'utilisateur
	private void assignClientRole(String token, String userId, String roleName) {
		List<Map<String, Object>> clients = authed(token).get()
				.uri(admin("/clients?clientId={clientId}"), props.realm(), props.rolesClientId())
				.retrieve()
				.body(new ParameterizedTypeReference<List<Map<String, Object>>>() {});
		if (clients == null || clients.isEmpty()) {
			throw new IllegalStateException("Client Keycloak introuvable : " + props.rolesClientId());
		}
		String clientUuid = (String) clients.getFirst().get("id");
		Map<String, Object> role = authed(token).get()
				.uri(admin("/clients/{client}/roles/{role}"), props.realm(), clientUuid, roleName)
				.retrieve()
				.body(new ParameterizedTypeReference<Map<String, Object>>() {});
		authed(token).post()
				.uri(admin("/users/{user}/role-mappings/clients/{client}"), props.realm(), userId, clientUuid)
				.contentType(MediaType.APPLICATION_JSON)
				.body(List.of(role))
				.retrieve()
				.toBodilessEntity();
	}


	public void assignClientRole(String userId, String roleName) {
		String token = adminToken();   // ← le nom de votre méthode qui récupère le token
		assignClientRole(token, userId, roleName);
	}

	// (4) E-mail d'invitation : l'agent choisit son mot de passe et vérifie son e-mail
	private void sendInvitation(String token, String userId) {
		authed(token).put()
				.uri(admin("/users/{user}/execute-actions-email?client_id={client}&redirect_uri={redirect}"),
						props.realm(), userId, props.rolesClientId(), props.redirectUri())
				.contentType(MediaType.APPLICATION_JSON)
				.body(List.of("UPDATE_PASSWORD", "VERIFY_EMAIL"))
				.retrieve()
				.toBodilessEntity();
	}

	/** Désactive le compte Keycloak : l'utilisateur ne peut plus se connecter. */
	public void disableUser(String userId) {
		authed(adminToken()).put()
				.uri(admin("/users/{user}"), props.realm(), userId)
				.contentType(MediaType.APPLICATION_JSON)
				.body(Map.of("enabled", false))
				.retrieve()
				.toBodilessEntity();
	}

	/** Supprime le compte Keycloak (annulation quand l'enregistrement en base échoue). */
	public void deleteUser(String userId) {
		deleteUser(adminToken(), userId);
	}

	private void deleteUser(String token, String userId) {
		authed(token).delete()
				.uri(admin("/users/{user}"), props.realm(), userId)
				.retrieve()
				.toBodilessEntity();
	}

	/** Client qui envoie le jeton admin sur chaque appel. */
	private RestClient authed(String token) {
		return http.mutate().defaultHeaders(h -> h.setBearerAuth(token)).build();
	}


	private String admin(String path) {
		return props.serverUrl() + "/admin/realms/{realm}" + path;
	}

	/** Crée l'organisation, ou renvoie celle qui existe déjà (reprise après un appel interrompu). */
	public String createOrganization(String name) {
		String token = adminToken();
		try {
			ResponseEntity<Void> response = authed(token).post()
				.uri("/admin/realms/{realm}/organizations", props.realm())
				.contentType(MediaType.APPLICATION_JSON)
				.body(Map.of(
					"name", name,
					"alias", name,
					"enabled", true,
					// Keycloak exige au moins un domaine, unique par organisation
					"domains", List.of(Map.of("name", name + ".ddclean.local", "verified", false))))
				.retrieve()
				.toBodilessEntity();

			String location = response.getHeaders().getLocation().getPath();
			return location.substring(location.lastIndexOf('/') + 1);
		} catch (HttpClientErrorException.Conflict e) {
			return findOrganizationId(token, name);
		}
	}

	private String findOrganizationId(String token, String name) {
		List<Map<String, Object>> orgs = authed(token).get()
			.uri("/admin/realms/{realm}/organizations?search={name}&exact=true", props.realm(), name)
			.retrieve()
			.body(new ParameterizedTypeReference<List<Map<String, Object>>>() {});
		if (orgs == null || orgs.isEmpty()) {
			throw new IllegalStateException("Organisation Keycloak introuvable : " + name);
		}
		return (String) orgs.getFirst().get("id");
	}


	public void addOrganizationMember(String orgId, String userId) {
		http.post()
			.uri("/admin/realms/{realm}/organizations/{orgId}/members", props.realm(), orgId)
			.headers(h -> h.setBearerAuth(adminToken()))
			.contentType(MediaType.APPLICATION_JSON)
			.body(userId)
			.retrieve()
			.onStatus(status -> status.value() == 409, (req, res) -> { /* déjà membre : OK */ })
			.onStatus(status -> status.value() == 404, (req, res) -> {
				throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
					"Organisation " + orgId + " ou utilisateur " + userId + " introuvable dans Keycloak");
			})
			.toBodilessEntity();
	}


}
