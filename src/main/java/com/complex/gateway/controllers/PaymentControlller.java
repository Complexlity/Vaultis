package com.complex.gateway.controllers;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.complex.gateway.model.PaymentModel;
import com.complex.gateway.repository.PaymentRepository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;


@RestController 
@RequestMapping("/api")
public class PaymentControlller {
    
    private final PaymentRepository paymentRepository;
    
    @GetMapping ("/payments")
    public String getPayments() {
        return "You got payments";
    }

    public PaymentControlller(PaymentRepository paymentRepository) {
        this.paymentRepository = paymentRepository;
    }

    @PostMapping("/payments")
    public ResponseEntity<String> postPayments(@Valid @RequestBody CardPaymentRequest request) {
        String cardNumber = request.cardNumber();
        String last4 = cardNumber.substring(cardNumber.length() - 4);

        PaymentModel payment = new PaymentModel(request.orderId(), request.customerId(), request.amount(), last4);
        //Save item to payment table
        paymentRepository.save(payment);
        String response = "Payment created \n " + payment.toString();
        return ResponseEntity.ok(response);
    }
    
@GetMapping("/payments")
public ResponseEntity<List<PaymentModel>> getAllPayments() {
    List<PaymentModel> payments = paymentRepository.findAll();
    return ResponseEntity.ok(payments);
}
    
    // @PostMapping ("/payments")
    // public String helloWorld() {
    //     return "Hello world";
    // }
}

  record CardPaymentRequest(
    @NotBlank(message = "Card Number is required")
    String cardNumber,

    @NotNull (message = "Payment amount is required")
    Integer amount,

    @NotBlank(message = "order Id is required")
    String orderId,

    @NotBlank (message = "customerId is missing")
    String customerId
) {}


// Accept card details, amount, `order_id`, `customer_id`. Return payment reference.