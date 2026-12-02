package com.clean.dd.invoice;

import com.clean.dd.common.ConflictException;
import com.clean.dd.common.NotFoundException;
import com.clean.dd.invoice.dto.InvoiceLineResponse;
import com.clean.dd.invoice.dto.InvoiceResponse;
import com.clean.dd.invoice.dto.InvoiceSummaryResponse;
import com.clean.dd.owner.Owner;
import com.clean.dd.owner.OwnerRepository;
import com.clean.dd.reservation.Reservation;
import com.clean.dd.shared.security.Caller;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

@Service
public class InvoiceService {

	/** Statut des réservations facturées. */
	static final String CONFIRMED = "CONFIRMED";

	/** Supplément appliqué quand le départ tombe un dimanche. */
	static final BigDecimal SUNDAY_SURCHARGE = new BigDecimal("10.00");

	private final OwnerRepository ownerRepository;
	private final InvoiceRepository invoiceRepository;
	private final InvoiceLineRepository invoiceLineRepository;
	private final Clock clock;

	public InvoiceService(OwnerRepository ownerRepository, InvoiceRepository invoiceRepository,
						  InvoiceLineRepository invoiceLineRepository, Clock clock) {
		this.ownerRepository = ownerRepository;
		this.invoiceRepository = invoiceRepository;
		this.invoiceLineRepository = invoiceLineRepository;
		this.clock = clock;
	}

	/**
	 * Facture du mois d'un propriétaire du client (ou de n'importe lequel pour ADMIN).
	 * Contenu : réservations CONFIRMED dont le départ tombe dans le mois et qui ne sont pas dans une autre
	 * facture, prix de la réservation + 10 € si le départ tombe un dimanche.
	 * Déjà établie → renvoyée à jour (voir {@link #refreshIfOpen}). month null → mois en cours.
	 */
	@Transactional
	public InvoiceResponse generate(Caller caller, UUID ownerId, YearMonth requestedMonth) {
		YearMonth month = requestedMonth != null ? requestedMonth : YearMonth.now(clock);
		Owner owner = findAccessibleOwner(caller, ownerId);
		Invoice existing = invoiceRepository.findByOwnerIdAndBillingMonth(ownerId, month.toString()).orElse(null);
		if (existing != null) {
			return toResponse(existing, refreshIfOpen(existing));
		}
		List<Reservation> reservations = billableReservations(ownerId, month);
		if (reservations.isEmpty()) {
			throw new NotFoundException("Aucune réservation confirmée à facturer en " + month + " pour " + owner.getName());
		}
		Invoice invoice = invoiceRepository.save(Invoice.create(owner, month, total(reservations)));
		return toResponse(invoice, saveLines(invoice, reservations));
	}

	/** Liste des factures, celle du mois en cours recalculée. */
	@Transactional
	public List<InvoiceSummaryResponse> listByOwner(Caller caller, UUID ownerId) {
		findAccessibleOwner(caller, ownerId);
		List<Invoice> invoices = invoiceRepository.findByOwnerIdOrderByBillingMonthDesc(ownerId);
		invoices.stream().filter(this::isOpen).forEach(this::recalculate);
		return invoices.stream().map(InvoiceSummaryResponse::from).toList();
	}

	/** Facture à jour : affichage et PDF passent par ici. */
	@Transactional
	public InvoiceResponse get(Caller caller, Long id) {
		Invoice invoice = invoiceRepository.findWithOwnerById(id)
				.filter(i -> caller.canAccess(i.getCustomer()))
				.orElseThrow(() -> new NotFoundException("Facture introuvable : " + id));
		return toResponse(invoice, refreshIfOpen(invoice));
	}

	/**
	 * Mois en cours → lignes et total recalculés depuis les réservations actuelles (mêmes id et numéro) :
	 * nouvelles réservations ajoutées, annulées retirées. Mois terminé (heure de Berlin) → facture figée.
	 */
	private List<InvoiceLine> refreshIfOpen(Invoice invoice) {
		return isOpen(invoice)
				? recalculate(invoice)
				: invoiceLineRepository.findByInvoiceIdOrderByCheckIn(invoice.getId());
	}

	private boolean isOpen(Invoice invoice) {
		return !YearMonth.parse(invoice.getBillingMonth()).isBefore(YearMonth.now(clock));
	}

	private List<InvoiceLine> recalculate(Invoice invoice) {
		invoiceLineRepository.deleteByInvoiceId(invoice.getId());
		List<Reservation> reservations = billableReservations(
				invoice.getOwner().getId(), YearMonth.parse(invoice.getBillingMonth()));
		invoice.recalculate(total(reservations));
		return saveLines(invoice, reservations);
	}

	private List<Reservation> billableReservations(UUID ownerId, YearMonth month) {
		List<Reservation> reservations = invoiceLineRepository.findUninvoicedReservations(
				ownerId, CONFIRMED, month.atDay(1), month.atEndOfMonth());
		List<String> withoutPrice = reservations.stream()
				.filter(r -> r.getPrice() == null)
				.map(Reservation::getBookingNumber)
				.toList();
		if (!withoutPrice.isEmpty()) {
			throw new ConflictException("Facture impossible : réservations sans prix " + String.join(", ", withoutPrice));
		}
		return reservations;
	}

	private static BigDecimal total(List<Reservation> reservations) {
		return reservations.stream()
				.map(r -> r.getPrice().add(sundaySurcharge(r.getCheckOut())))
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	private List<InvoiceLine> saveLines(Invoice invoice, List<Reservation> reservations) {
		return invoiceLineRepository.saveAll(reservations.stream()
				.map(r -> InvoiceLine.create(invoice, r, sundaySurcharge(r.getCheckOut())))
				.toList());
	}

	static BigDecimal sundaySurcharge(LocalDate departure) {
		return departure.getDayOfWeek() == DayOfWeek.SUNDAY ? SUNDAY_SURCHARGE : BigDecimal.ZERO;
	}

	private static InvoiceResponse toResponse(Invoice invoice, List<InvoiceLine> lines) {
		return new InvoiceResponse(InvoiceSummaryResponse.from(invoice),
				lines.stream().map(InvoiceLineResponse::from).toList());
	}

	private Owner findAccessibleOwner(Caller caller, UUID ownerId) {
		return ownerRepository.findById(ownerId)
				.filter(o -> caller.canAccess(o.getCustomer()))
				.orElseThrow(() -> new NotFoundException("Propriétaire introuvable : " + ownerId));
	}
}
