package com.clean.dd.customer;

import com.clean.dd.customer.dto.CustomerResponse;
import com.clean.dd.shared.keycloak.KeycloakAdminClient;
import com.clean.dd.shared.security.AuthenticatedCustomer;
import org.springframework.data.domain.Sort;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.springframework.security.authorization.AuthorityReactiveAuthorizationManager.hasRole;

@Service
public class CustomerService {

	private final CustomerRepository customerRepository;
	private final KeycloakAdminClient keycloakAdminClient;
	private static final String ROLES_CLIENT = "order-management-app";

	public CustomerService(CustomerRepository customerRepository, KeycloakAdminClient keycloakAdminClient) {
		this.customerRepository = customerRepository;
		this.keycloakAdminClient = keycloakAdminClient;
	}

	@Transactional(readOnly = true)
	public List<CustomerResponse> listAll() {
		return customerRepository.findAll(Sort.by("email")).stream()
				.map(CustomerResponse::from)
				.toList();
	}

	/**
	 * Just-In-Time provisioning : renvoie le client du token, en le créant s'il n'existe pas encore,
	 * puis met son profil à jour avec les claims du token (adresse, raison sociale, n° de TVA...).
	 * Rejoint la transaction de l'appelant : client et propriétaire sont validés ensemble.
	 */
	@Transactional
	public Customer getOrCreate(CustomerIdentity identity) {
		Customer customer = customerRepository.findById(identity.id())
			.orElseGet(() -> {
				customerRepository.insertIfAbsent(identity.id(), identity.email(), identity.username());
				return customerRepository.findById(identity.id()).orElseThrow();
			});
		// appeler update a chaque fois ne coute rien car les donnees serront en memoire
		// et Hibernate les insereras que s'il on changees
		// dans le cas contraire les donneer reste en memoire
		customer.updateProfile(identity);
		return customer;
	}

	@Transactional
	public Customer onboard(Jwt jwt) {
		   Customer customer  = getOrCreate(AuthenticatedCustomer.identityOf(jwt));

		// Le rôle est la dernière étape : s'il est dans le token, tout est déjà fait
		if (hasRole(jwt, "CUSTOMER")) {
			return customer;
		}
		   String keycloakId = jwt.getSubject();  // recuperer l'id du customer dans keycloack
		   // 2. Keycloak : organisation, membre, rôle ADMIN
		   String orgId = keycloakAdminClient.createOrganization("tenant-" + customer.getId());
		   keycloakAdminClient.addOrganizationMember(orgId, keycloakId);
		   keycloakAdminClient.assignClientRole(keycloakId, "CUSTOMER");

		   return customer;
	}


	private boolean hasRole(Jwt jwt, String role) {
		Map<String, Object> access = jwt.getClaimAsMap("resource_access");
		if (access == null || !(access.get(ROLES_CLIENT) instanceof Map<?, ?> client)) {
			return false;
		}
		return client.get("roles") instanceof Collection<?> roles && roles.contains(role);
	}


}
