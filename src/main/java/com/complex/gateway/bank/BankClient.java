package com.complex.gateway.bank;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.util.concurrent.ThreadLocalRandom;

@Service
public class BankClient {

    private static final String BANK_AUTH_PATH = "/api/v1/authorizations";
    private static final String BANK_VOID_PATH = "/api/v1/voids";
    private static final String BANK_CAPTURE_PATH = "/api/v1/captures";
    private static final String BANK_REFUND_PATH = "/api/v1/refunds";
    private static final int MAX_RETRIES = 3;
    private static final long BASE_DELAY_MILLIS = 1000;
    private static final long MAX_DELAY_MILLIS = 8000;
    private static final int CONNECT_TIMEOUT_MILLIS = 5000;
    private static final int READ_TIMEOUT_MILLIS = 5000;

    private final String bankBaseUrl;
    private final RestTemplate restTemplate;

    public BankClient(@Value("${bank.url:http://localhost:8787}") String bankBaseUrl) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
        factory.setReadTimeout(READ_TIMEOUT_MILLIS);
        this.restTemplate = new RestTemplate(factory);
        this.bankBaseUrl = bankBaseUrl.endsWith("/") ? bankBaseUrl.substring(0, bankBaseUrl.length() - 1) : bankBaseUrl;
    }

    public BankAuthorizationResponse authorize(BankAuthorizationRequest request, String idempotencyKey) {
        int attempt = 0;
        while (true) {
            attempt++;

            try {
                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(MediaType.APPLICATION_JSON);
                headers.set("Idempotency-Key", idempotencyKey);

                HttpEntity<BankAuthorizationRequest> entity = new HttpEntity<>(request, headers);

                return restTemplate.exchange(
                        bankBaseUrl + BANK_AUTH_PATH,
                        HttpMethod.POST,
                        entity,
                        BankAuthorizationResponse.class
                ).getBody();

            } catch (HttpClientErrorException e) {
                if (e.getStatusCode() == HttpStatus.BAD_REQUEST || e.getStatusCode() == HttpStatus.PAYMENT_REQUIRED) {
                    throw new BankException("Bank declined: " + e.getMessage(), false);
                }
                throw new BankException("Bank client error: " + e.getMessage(), false);

            } catch (HttpServerErrorException | ResourceAccessException e) {
                if (attempt >= MAX_RETRIES) {
                    throw new BankException("Bank unavailable after " + MAX_RETRIES + " attempts", true);
                }
                sleep(backoffMillis(attempt));
            }
        }
    }

    public BankCaptureResponse capture(BankCaptureRequest request, String idempotencyKey) {
        int attempt = 0;
        while (true) {
            attempt++;

            try {
                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(MediaType.APPLICATION_JSON);
                headers.set("Idempotency-Key", idempotencyKey);

                HttpEntity<BankCaptureRequest> entity = new HttpEntity<>(request, headers);

                return restTemplate.exchange(
                        bankBaseUrl + BANK_CAPTURE_PATH,
                        HttpMethod.POST,
                        entity,
                        BankCaptureResponse.class
                ).getBody();

            } catch (HttpClientErrorException e) {
                if (e.getStatusCode() == HttpStatus.BAD_REQUEST) {
                    throw new BankException("Bank declined capture: " + e.getMessage(), false);
                }
                throw new BankException("Bank client error: " + e.getMessage(), false);

            } catch (HttpServerErrorException | ResourceAccessException e) {
                if (attempt >= MAX_RETRIES) {
                    throw new BankException("Bank unavailable after " + MAX_RETRIES + " attempts", true);
                }
                sleep(backoffMillis(attempt));
            }
        }
    }

    public BankVoidResponse voidAuthorization(BankVoidRequest request, String idempotencyKey) {
        int attempt = 0;
        while (true) {
            attempt++;

            try {
                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(MediaType.APPLICATION_JSON);
                headers.set("Idempotency-Key", idempotencyKey);

                HttpEntity<BankVoidRequest> entity = new HttpEntity<>(request, headers);

                return restTemplate.exchange(
                        bankBaseUrl + BANK_VOID_PATH,
                        HttpMethod.POST,
                        entity,
                        BankVoidResponse.class
                ).getBody();

            } catch (HttpClientErrorException e) {
                if (e.getStatusCode() == HttpStatus.BAD_REQUEST) {
                    throw new BankException("Bank declined void: " + e.getMessage(), false);
                }
                throw new BankException("Bank client error: " + e.getMessage(), false);

            } catch (HttpServerErrorException | ResourceAccessException e) {
                if (attempt >= MAX_RETRIES) {
                    throw new BankException("Bank unavailable after " + MAX_RETRIES + " attempts", true);
                }
                sleep(backoffMillis(attempt));
            }
        }
    }

    public BankRefundResponse refund(BankRefundRequest request, String idempotencyKey) {
        int attempt = 0;
        while (true) {
            attempt++;

            try {
                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(MediaType.APPLICATION_JSON);
                headers.set("Idempotency-Key", idempotencyKey);

                HttpEntity<BankRefundRequest> entity = new HttpEntity<>(request, headers);

                return restTemplate.exchange(
                        bankBaseUrl + BANK_REFUND_PATH,
                        HttpMethod.POST,
                        entity,
                        BankRefundResponse.class
                ).getBody();

            } catch (HttpClientErrorException e) {
                throw new BankException(e.getMessage(), false);

            } catch (HttpServerErrorException | ResourceAccessException e) {
                if (attempt >= MAX_RETRIES) {
                    throw new BankException("Bank unavailable after " + MAX_RETRIES + " attempts", true);
                }
                sleep(backoffMillis(attempt));
            }
        }
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * @param attempt the current attempt number (1-based, after a failure)
     * @return delay in milliseconds to sleep before the next retry
     */
    private long backoffMillis(int attempt) {
      long exponentialDelay = BASE_DELAY_MILLIS * (long) Math.pow(2, attempt - 1);
    long cappedDelay = Math.min(exponentialDelay, MAX_DELAY_MILLIS);
   
    //we use 25% which is often industry standard
    double jitterFactor = ThreadLocalRandom.current().nextDouble(-0.25, 0.25);

    long finalDelay = (long) (cappedDelay * (1.0 + jitterFactor));

    return Math.max(finalDelay, 0);
}

}
