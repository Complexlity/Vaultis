package com.complex.gateway.controllers;

import javax.smartcardio.Card;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

@RestController 
@RequestMapping("/api")
public class PaymentControlller {
  
    
    @GetMapping ("/payments")
    public String getPayments() {
        return "You got payments";
    }

    @PostMapping("/payments")
    public ResponseEntity<String> postPayments(@Valid @RequestBody CardPaymentRequest request) {
        return ResponseEntity.ok("Payment is valid");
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