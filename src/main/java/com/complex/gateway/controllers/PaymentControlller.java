package com.complex.gateway.controllers;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController 
@RequestMapping("/api")
public class PaymentControlller {
    
    
    @GetMapping ("/payments")
    public String getPayments() {
        return "You got payments";
    }
}
