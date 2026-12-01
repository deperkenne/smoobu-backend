package com.clean.dd.customer;

import com.clean.dd.customer.dto.CustomerResponse;
import com.clean.dd.owner.dto.CreateOwnerRequest;
import com.clean.dd.owner.dto.OwnerResponse;
import com.clean.dd.shared.security.AuthenticatedCustomer;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Route publique (sans jeton) : tous les customers existants. */
@RestController
@RequestMapping("/api/customers")
public class CustomerController {

	private final CustomerService customerService;

	public CustomerController(CustomerService customerService) {
		this.customerService = customerService;
	}

	@GetMapping
	public List<CustomerResponse> listAll() {
		return customerService.listAll();
	}

	@PostMapping("/onboarding")
	@ResponseStatus(HttpStatus.CREATED)
	public Customer create(@AuthenticationPrincipal Jwt jwt) {
		return customerService.onboard(jwt);
	}

}
