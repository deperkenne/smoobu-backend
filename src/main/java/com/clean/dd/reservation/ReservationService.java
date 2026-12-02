package com.clean.dd.reservation;

import com.clean.dd.common.NotFoundException;
import com.clean.dd.job.CleaningJobService;
import com.clean.dd.owner.Property;
import com.clean.dd.owner.PropertyRepository;
import com.clean.dd.owner.Room;
import com.clean.dd.owner.RoomRepository;
import com.clean.dd.reservation.dto.ReservationResponse;
import com.clean.dd.reservation.dto.SimulateReservationRequest;
import com.clean.dd.shared.security.Caller;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class ReservationService {

	/** Numéro de chambre par défaut quand l'e-mail Smoobu n'en donne pas : le logement n'a qu'une chambre. */
	static final String SINGLE_ROOM = "unique";

	private final ReservationRepository reservationRepository;
	private final PropertyRepository propertyRepository;
	private final RoomRepository roomRepository;
	private final CleaningJobService cleaningJobService;

	public ReservationService(ReservationRepository reservationRepository, PropertyRepository propertyRepository,
							  RoomRepository roomRepository, CleaningJobService cleaningJobService) {
		this.reservationRepository = reservationRepository;
		this.propertyRepository = propertyRepository;
		this.roomRepository = roomRepository;
		this.cleaningJobService = cleaningJobService;
	}

	/**
	 * Crée chaque réservation, ou la met à jour si bookingReference existe déjà (jamais de doublon).
	 * Sans roomNumber, le logement n'a qu'une chambre : roomNumber = "unique" et prix de sa seule chambre
	 * (vide si le logement a 0 ou plusieurs chambres).
	 * Statut CANCELLED : la réservation existante (retrouvée par son Buchungsnummer) passe en CANCELLED,
	 * rien d'autre ne change ; Buchungsnummer inconnu → annulation ignorée (absente de la réponse), rien n'est inséré.
	 * Chaque réservation crée ou replanifie son ménage ; une annulation annule le ménage pas encore commencé.
	 * Tout ou rien : un logement introuvable, ou une chambre donnée mais introuvable, annule toute la liste.
	 */
	@Transactional
	public List<ReservationResponse> simulate(List<SimulateReservationRequest> requests) {
		return requests.stream().map(this::simulateOne).flatMap(Optional::stream).toList();
	}

	private Optional<ReservationResponse> simulateOne(SimulateReservationRequest request) {
		String bookingReference = request.bookingReference().strip();
		if (Reservation.CANCELLED.equalsIgnoreCase(request.status().strip())) {
			return cancel(bookingReference);
		}
		String emailLabel = request.emailLabel().strip();
		Property property = propertyRepository.findByEmailLabel(emailLabel)
				.orElseThrow(() -> new NotFoundException("Aucun logement avec l'emailLabel '" + emailLabel + "'"));
		BookedRoom room = resolveRoom(property, emailLabel, request.roomNumber());
		Reservation reservation = upsert(request, bookingReference, property, room);
		cleaningJobService.planFor(reservation);
		return Optional.of(ReservationResponse.from(reservation));
	}

	/** Annule la réservation existante et son ménage ; Buchungsnummer inconnu → vide (annulation ignorée). */
	private Optional<ReservationResponse> cancel(String bookingReference) {
		return reservationRepository.findByBookingNumber(bookingReference)
				.map(reservation -> {
					reservation.cancel();
					cleaningJobService.cancelFor(reservation);
					return ReservationResponse.from(reservation);
				});
	}

	/**
	 * Chambre donnée : son prix, 404 si elle n'existe pas dans le logement.
	 * Sans chambre : "unique" et le prix de la seule chambre du logement (vide s'il en a 0 ou plusieurs).
	 */
	private BookedRoom resolveRoom(Property property, String emailLabel, String requestedRoomNumber) {
		if (requestedRoomNumber != null && !requestedRoomNumber.isBlank()) {
			String roomNumber = requestedRoomNumber.strip();
			BigDecimal price = roomRepository.findByPropertyIdAndNumber(property.getId(), roomNumber)
					.map(Room::getPrice)
					.orElseThrow(() -> new NotFoundException(
							"Aucune chambre '" + roomNumber + "' dans le logement '" + emailLabel + "'"));
			return new BookedRoom(roomNumber, price);
		}
		List<Room> rooms = roomRepository.findByPropertyIdOrderByNumber(property.getId());
		return new BookedRoom(SINGLE_ROOM, rooms.size() == 1 ? rooms.getFirst().getPrice() : null);
	}

	/** Crée la réservation, ou met à jour celle qui a déjà ce bookingReference (jamais de doublon). */
	private Reservation upsert(SimulateReservationRequest request, String bookingReference, Property property,
							   BookedRoom room) {
		Optional<Reservation> existing = reservationRepository.findByBookingNumber(bookingReference);
		if (existing.isEmpty()) {
			return reservationRepository.save(Reservation.create(property, room.number(), room.price(), bookingReference,
					request.arrivalDate(), request.arrivalDay(), request.departureDate(),
					request.channel(), request.status()));
		}
		Reservation reservation = existing.get();
		reservation.update(property, room.number(), room.price(), request.arrivalDate(), request.arrivalDay(),
				request.departureDate(), request.channel(), request.status());
		return reservation;
	}

	/** Chambre réservée et son prix au moment de la réservation. */
	private record BookedRoom(String number, BigDecimal price) {
	}

	@Transactional(readOnly = true)
	public List<ReservationResponse> listCancelled(Caller caller) {
		List<Reservation> reservations = caller.admin()
				? reservationRepository.findByStatusOrderByCancelledAtDesc(Reservation.CANCELLED)
				: reservationRepository.findByStatusAndAccount(Reservation.CANCELLED, caller.customerId());
		return reservations.stream()
				.map(ReservationResponse::from)
				.toList();
	}

	@Transactional(readOnly = true)
	public List<ReservationResponse> listAll() {
		return reservationRepository.findAllByOrderByCheckInAsc().stream()
				.map(ReservationResponse::from)
				.toList();
	}

	/** Réservations du customer connecté (lu dans le jeton), triées par date d'arrivée. */
	@Transactional(readOnly = true)
	public List<ReservationResponse> listMine(Caller caller) {
		return reservationRepository.findByCustomer(caller.customerId()).stream()
				.map(ReservationResponse::from)
				.toList();
	}

	@Transactional(readOnly = true)
	public List<ReservationResponse> listByProperty(Caller caller, UUID propertyId, LocalDate from, LocalDate to) {
		if (from != null && to != null && from.isAfter(to)) {
			throw new IllegalArgumentException("'from' doit être antérieur ou égal à 'to'");
		}
		propertyRepository.findById(propertyId)
				.filter(p -> caller.canAccess(p.getCustomer()))
				.orElseThrow(() -> new NotFoundException("Logement introuvable : " + propertyId));
		return reservationRepository.findByPropertyInPeriod(propertyId, from, to).stream()
				.map(ReservationResponse::from)
				.toList();
	}

	@Transactional(readOnly = true)
	public ReservationResponse get(Caller caller, Long id) {
		return reservationRepository.findById(id)
				.filter(r -> caller.canAccess(r.getProperty().getCustomer()))
				.map(ReservationResponse::from)
				.orElseThrow(() -> new NotFoundException("Réservation introuvable : " + id));
	}
}
