/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on
 * an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.apache.fineract.los.cucumber.steps;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.cucumber.java.Before;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.fineract.los.bridge.FineractClientProperties;
import org.apache.fineract.los.config.ProductionConfigurationValidator;
import org.apache.fineract.los.domain.ApplicantProfile;
import org.apache.fineract.los.domain.LoanApplication;
import org.apache.fineract.los.domain.enums.LoanApplicationStatus;
import org.apache.fineract.los.repository.ApplicantProfileRepository;
import org.apache.fineract.los.repository.LoanApplicationRepository;
import org.apache.fineract.los.security.JwtProperties;
import org.apache.fineract.los.security.JwtService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

public class TenantSecuritySteps {

  private static final String TENANT_HEADER = "X-Fineract-Platform-TenantId";
  private static final AtomicInteger APPLICATION_SEQUENCE = new AtomicInteger(10000);

  @Autowired private WebApplicationContext webApplicationContext;

  private MockMvc mockMvc;

  @Autowired private JwtService jwtService;

  @Autowired private LoanApplicationRepository applicationRepository;

  @Autowired private ApplicantProfileRepository profileRepository;

  private String applicationRef;
  private LoanApplicationStatus currentStatus;
  private int responseStatus;
  private String responseBody;
  private String validationFailure;

  @Before
  public void configureMockMvc() {
    mockMvc =
        MockMvcBuilders.webAppContextSetup(webApplicationContext)
            .apply(SecurityMockMvcConfigurers.springSecurity())
            .build();
  }

  @Given("an application with applicant client {long} exists in tenant {string}")
  public void applicationExists(long clientId, String tenant) {
    applicationRef = "LOS-2026-%05d".formatted(APPLICATION_SEQUENCE.incrementAndGet());
    LoanApplication application = new LoanApplication();
    application.setApplicationRef(applicationRef);
    application.setTenantId(tenant);
    application.setStatus(LoanApplicationStatus.DRAFT);
    application.setRequestedAmount(new BigDecimal("500.00"));
    application.setCurrency("USD");
    application.setLoanPurpose("Cross tenant Cucumber scenario");
    application.setTenorMonths(12);
    application.setFineractLoanProductId(1L);
    application.setExpectedDisbursementDate(LocalDate.of(2026, 12, 20));
    LoanApplication saved = applicationRepository.saveAndFlush(application);

    ApplicantProfile profile = new ApplicantProfile();
    profile.setApplication(saved);
    profile.setTenantId(tenant);
    profile.setFullName("Cross Tenant Applicant");
    profile.setFineractClientId(clientId);
    profileRepository.saveAndFlush(profile);
    currentStatus = LoanApplicationStatus.DRAFT;
  }

  @When("a tenant {string} customer with client {long} reads the application")
  public void customerReadsApplication(String tenant, long clientId) throws Exception {
    final String token = jwtService.generateToken("customer-" + tenant, clientId, tenant);
    final MvcResult result =
        mockMvc
            .perform(
                get("/api/v1/customer/loan-applications/{ref}", applicationRef)
                    .header("Authorization", "Bearer " + token)
                    .header(TENANT_HEADER, tenant))
            .andReturn();
    responseStatus = result.getResponse().getStatus();
  }

  @When(
      "a tenant {string} customer with client {long} reads the application without a tenant header")
  public void customerReadsWithoutTenantHeader(String tenant, long clientId) throws Exception {
    final String token = jwtService.generateToken("customer-" + tenant, clientId, tenant);
    MvcResult result =
        mockMvc
            .perform(
                get("/api/v1/customer/loan-applications/{ref}", applicationRef)
                    .header("Authorization", "Bearer " + token))
            .andReturn();
    responseStatus = result.getResponse().getStatus();
    responseBody = result.getResponse().getContentAsString();
  }

  @When(
      "a tenant {string} customer with client {long} reads the application using tenant header {string}")
  public void customerReadsUsingTenantHeader(String tenant, long clientId, String requestedTenant)
      throws Exception {
    final String token = jwtService.generateToken("customer-" + tenant, clientId, tenant);
    responseStatus =
        mockMvc
            .perform(
                get("/api/v1/customer/loan-applications/{ref}", applicationRef)
                    .header("Authorization", "Bearer " + token)
                    .header(TENANT_HEADER, requestedTenant))
            .andReturn()
            .getResponse()
            .getStatus();
  }

  @When("a tenant {string} loan officer attempts to approve the application")
  public void staffAttemptsCrossTenantApproval(String tenant) throws Exception {
    final String token = jwtService.generateStaffToken("officer-a", tenant, "ROLE_LOAN_OFFICER");
    responseStatus =
        mockMvc
            .perform(
                post("/api/v1/loan-applications/{ref}/approval-decisions", applicationRef)
                    .header("Authorization", "Bearer " + token)
                    .header(TENANT_HEADER, tenant)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"decision\":\"APPROVE\",\"comments\":\"Approval attempt\"}"))
            .andReturn()
            .getResponse()
            .getStatus();
  }

  @When("a tenant {string} loan officer reads the application without a tenant header")
  public void staffReadsWithoutTenantHeader(String tenant) throws Exception {
    final String token = jwtService.generateStaffToken("officer-a", tenant, "ROLE_LOAN_OFFICER");
    final MvcResult result =
        mockMvc
            .perform(
                get("/api/v1/loan-applications/{ref}", applicationRef)
                    .header("Authorization", "Bearer " + token))
            .andReturn();
    responseStatus = result.getResponse().getStatus();
    responseBody = result.getResponse().getContentAsString();
  }

  @When("an administrator for tenant {string} requests staff for tenant {string}")
  public void administratorReadsOtherTenantStaff(String trustedTenant, String requestedTenant)
      throws Exception {
    responseStatus =
        mockMvc
            .perform(
                get("/api/v1/admin/staff")
                    .header(TENANT_HEADER, trustedTenant)
                    .param("tenantId", requestedTenant)
                    .with(authentication(adminAuthentication())))
            .andReturn()
            .getResponse()
            .getStatus();
  }

  @When("an administrator for tenant {string} registers a customer for tenant {string}")
  public void administratorRegistersOtherTenantCustomer(
      String trustedTenant, String requestedTenant) throws Exception {
    responseStatus =
        mockMvc
            .perform(
                post("/api/v1/admin/customers")
                    .header(TENANT_HEADER, trustedTenant)
                    .with(authentication(adminAuthentication()))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"username\":\"cross-tenant\",\"password\":\"long-enough-password\","
                            + "\"fineractClientId\":777,\"tenantId\":\""
                            + requestedTenant
                            + "\"}"))
            .andReturn()
            .getResponse()
            .getStatus();
  }

  @When("the production configuration validator runs without required settings")
  public void productionConfigurationValidatorRuns() {
    final MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles("production");
    try {
      new ProductionConfigurationValidator(
              environment,
              new FineractClientProperties(),
              new JwtProperties(),
              new org.apache.fineract.los.config.WebSecurityProperties())
          .validate();
    } catch (IllegalStateException expected) {
      validationFailure = expected.getMessage();
    }
  }

  @Then("the request is denied with HTTP status {int}")
  public void requestIsDenied(int status) {
    assertThat(responseStatus).withFailMessage("Response body: %s", responseBody).isEqualTo(status);
  }

  @Then("the request succeeds with HTTP status {int}")
  public void requestSucceeds(int status) {
    assertThat(responseStatus).withFailMessage("Response body: %s", responseBody).isEqualTo(status);
  }

  @Then("the application remains DRAFT")
  public void applicationRemainsDraft() {
    final LoanApplication application =
        applicationRepository
            .findByApplicationRefAndTenantId(applicationRef, "tenant-b")
            .orElseThrow();
    assertThat(application.getStatus()).isEqualTo(currentStatus);
  }

  @Then("startup validation fails with a missing configuration error")
  public void startupValidationFails() {
    assertThat(validationFailure).contains("Missing required production configuration");
  }

  private TestingAuthenticationToken adminAuthentication() {
    return new TestingAuthenticationToken(
        "tenant-a-admin", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
  }
}
