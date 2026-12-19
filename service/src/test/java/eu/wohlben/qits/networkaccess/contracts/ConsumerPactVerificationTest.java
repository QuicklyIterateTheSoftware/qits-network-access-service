package eu.wohlben.qits.networkaccess.contracts;

import static org.junit.jupiter.api.Assertions.fail;

import au.com.dius.pact.core.model.Interaction;
import au.com.dius.pact.core.model.Pact;
import au.com.dius.pact.core.model.ProviderState;
import au.com.dius.pact.provider.junit5.HttpTestTarget;
import au.com.dius.pact.provider.junit5.PactVerificationContext;
import au.com.dius.pact.provider.junit5.PactVerificationInvocationContextProvider;
import au.com.dius.pact.provider.junitsupport.Provider;
import au.com.dius.pact.provider.junitsupport.State;
import au.com.dius.pact.provider.junitsupport.loader.PactSource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestIdentityAssociation;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.net.URL;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * <b>Verifies every consumer's pact against the running qits-network-access</b>, the way
 * qits-stt-service and qits-edge-service do.
 *
 * <p>Each consumer publishes its pact as a jar holding {@code
 * pacts/<consumer>_qits-network-access-service.json}; this repository pins the jar as a test
 * dependency and {@link ClasspathPactLoader} finds it. Today: qits-landing-app's and
 * qits-platform-access-monorepo's.
 *
 * <p>Each interaction runs over real HTTP as an operator holding {@code qits:admin}; the gateway's
 * (consumer {@value #GATEWAY_CONSUMER}) as the gateway's own service client, the one caller its
 * report API admits; qits-onboarding's ({@value #ONBOARDING_CONSUMER}) as its own service client,
 * the one caller of the enrollment doors. Every {@code
 * @State} method delegates to {@link ProviderStates}; {@link #target} fails an unknown state, and an
 * interaction without {@code comments.references.qits-call} or {@code qits-trigger}.
 */
@QuarkusTest
@Provider(ConsumerPactVerificationTest.PROVIDER)
@PactSource(ClasspathPactLoader.class)
@TestSecurity(user = ProviderStates.OPERATOR, roles = "qits:admin")
class ConsumerPactVerificationTest {

  /** The provider's name in a pact: the repository name, not the application name. */
  static final String PROVIDER = "qits-network-access-service";

  static {
    // pact-jvm reports usage metrics over the network unless told not to; a test never should.
    System.setProperty("pact_do_not_track", "true");
  }

  /** The gateway's repository name, as its pact names the consumer. */
  static final String GATEWAY_CONSUMER = "qits-gateway-service";

  /**
   * qits-onboarding's repository name, as its pact names the consumer: its interactions run as its
   * own service client, the one caller the enrollment doors admit (qits-4229).
   */
  static final String ONBOARDING_CONSUMER = "qits-onboarding-goservice";

  @Inject ProviderStates states;

  @Inject TestIdentityAssociation identities;

  @TestHTTPResource("/")
  URL base;

  @BeforeEach
  void target(PactVerificationContext context, Pact pact, Interaction interaction) {
    if (context == null) {
      return; // No pact: nothing to target.
    }
    String consumer = pact.getConsumer().getName();
    if (GATEWAY_CONSUMER.equals(consumer)) {
      identities.setTestIdentity(ProviderStates.serviceClient(ProviderStates.GATEWAY));
    }
    if (ONBOARDING_CONSUMER.equals(consumer)) {
      identities.setTestIdentity(ProviderStates.serviceClient(ProviderStates.ONBOARDING));
    }
    for (ProviderState state : interaction.getProviderStates()) {
      if (!states.names().contains(state.getName())) {
        fail(
            "Consumer '"
                + consumer
                + "' needs the provider state '"
                + state.getName()
                + "' (interaction '"
                + interaction.getDescription()
                + "'), which qits-network-access does not answer for — it answers for "
                + states.names());
      }
    }
    var references = interaction.getComments().get("references");
    for (String key : List.of("qits-call", "qits-trigger")) {
      if (references == null || !references.isObject() || !references.asObject().has(key)) {
        fail(
            "Consumer '"
                + consumer
                + "' interaction '"
                + interaction.getDescription()
                + "' carries no comments.references."
                + key);
      }
    }
    context.setTarget(new HttpTestTarget(base.getHost(), base.getPort()));
  }

  @TestTemplate
  @ExtendWith(PactVerificationInvocationContextProvider.class)
  void consumerPactHolds(PactVerificationContext context) {
    if (context != null) {
      context.verifyInteraction();
    }
  }

  // --- the states: each one line into the registry -------------------------------------------

  @State(ProviderStates.AN_ANNOUNCED_PRIVATE_EDGE)
  Map<String, String> anAnnouncedPrivateEdge() {
    return states.params(ProviderStates.AN_ANNOUNCED_PRIVATE_EDGE);
  }

  @State(ProviderStates.A_DEVICE_PEER)
  Map<String, String> aDevicePeer() {
    return states.params(ProviderStates.A_DEVICE_PEER);
  }

  @State(ProviderStates.A_JOINED_NODE)
  Map<String, String> aJoinedNode() {
    return states.params(ProviderStates.A_JOINED_NODE);
  }

  @State(ProviderStates.A_TARGET_TO_JOIN)
  Map<String, String> aTargetToJoin() {
    return states.params(ProviderStates.A_TARGET_TO_JOIN);
  }

  @State(ProviderStates.A_DEVICE_PEER_BEHIND_THE_GATEWAY)
  Map<String, String> aDevicePeerBehindTheGateway() {
    return states.params(ProviderStates.A_DEVICE_PEER_BEHIND_THE_GATEWAY);
  }

  @State(ProviderStates.A_WORKSTATION_TO_CONNECT)
  Map<String, String> aWorkstationToConnect() {
    return states.params(ProviderStates.A_WORKSTATION_TO_CONNECT);
  }

  @State(ProviderStates.A_DEVICE_TO_ENROLL)
  Map<String, String> aDeviceToEnroll() {
    return states.params(ProviderStates.A_DEVICE_TO_ENROLL);
  }

  @State(ProviderStates.AN_ENROLLED_DEVICE)
  Map<String, String> anEnrolledDevice() {
    return states.params(ProviderStates.AN_ENROLLED_DEVICE);
  }

  @State(ProviderStates.NO_EDGE_YET)
  Map<String, String> noEdgeYet() {
    return states.params(ProviderStates.NO_EDGE_YET);
  }

  @State(ProviderStates.AN_ENROLLED_DEVICE_FOR_ANOTHER_CLIENT)
  Map<String, String> anEnrolledDeviceForAnotherClient() {
    return states.params(ProviderStates.AN_ENROLLED_DEVICE_FOR_ANOTHER_CLIENT);
  }
}
