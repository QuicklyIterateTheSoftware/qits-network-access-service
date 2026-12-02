package eu.wohlben.qits.networkaccess.idp;

import eu.wohlben.qits.networkaccess.control.UserNames;
import eu.wohlben.qits.networkaccess.idp.IdpUserSubjects.SubjectView;
import eu.wohlben.qits.networkaccess.system.SystemBearer;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.jboss.logging.Logger;

/**
 * Subject to username, the epic qits-2909 resolver (qits-2958): one small copy in each publisher
 * rather than a shared library, so each keeps its own pact against qits-idp.
 *
 * <ul>
 *   <li><b>A person</b> (a UUID subject, their account id) is looked up in qits-idp's {@code
 *       listUserSubjects} with this service's own {@code qits:system} bearer. The whole list is
 *       kept for {@link #FRESH}: a rename shows within minutes, and a registration costs no call
 *       while the list is fresh.
 *   <li><b>An agent or a service client</b> ({@code tok-…}) is already a readable client id and is
 *       answered unchanged; qits-idp has no account for it.
 *   <li><b>On failure</b> (qits-idp unreachable or refusing, no bearer) the last list read is used
 *       if there is one, else the name is empty and the event goes out without it. qits-idp is
 *       asked at most once per {@link #RETRY_AFTER} on a miss, so an unknown subject or an outage
 *       does not turn every registration into a call.
 * </ul>
 */
@ApplicationScoped
public class IdpUserNames implements UserNames {

  static final Duration FRESH = Duration.ofMinutes(10);

  static final Duration RETRY_AFTER = Duration.ofSeconds(30);

  private static final Logger LOG = Logger.getLogger(IdpUserNames.class);

  @Inject @RestClient IdpUserSubjects idp;

  @Inject SystemBearer bearer;

  Clock clock = Clock.systemUTC();

  private volatile Map<String, String> names = Map.of();

  private volatile Instant readAt;

  private Instant askedAt;

  /** The lookup over a given client, bearer and clock, outside CDI: the pact and the unit test. */
  public static IdpUserNames over(IdpUserSubjects idp, SystemBearer bearer, Clock clock) {
    IdpUserNames names = new IdpUserNames();
    names.idp = idp;
    names.bearer = bearer;
    names.clock = clock;
    return names;
  }

  @Override
  public Optional<String> of(String subject) {
    if (subject == null || subject.isBlank()) {
      return Optional.empty();
    }
    if (!isUuid(subject)) {
      return Optional.of(subject);
    }
    String known = names.get(subject);
    if (known == null || !fresh()) {
      refresh();
      known = names.get(subject);
    }
    return Optional.ofNullable(known);
  }

  private boolean fresh() {
    Instant at = readAt;
    return at != null && clock.instant().isBefore(at.plus(FRESH));
  }

  private synchronized void refresh() {
    Instant now = clock.instant();
    if (askedAt != null && now.isBefore(askedAt.plus(RETRY_AFTER))) {
      return;
    }
    askedAt = now;
    try {
      Optional<String> authorization = bearer.authorization();
      if (authorization.isEmpty()) {
        LOG.debug("no qits bearer (the client is off): people's names are left out of events");
        return;
      }
      List<SubjectView> answer = idp.listUserSubjects(authorization.get());
      Map<String, String> read = new HashMap<>();
      for (SubjectView view : answer == null ? List.<SubjectView>of() : answer) {
        if (view != null && view.subject() != null && view.username() != null) {
          read.put(view.subject(), view.username());
        }
      }
      names = Map.copyOf(read);
      readAt = now;
    } catch (RuntimeException failed) {
      LOG.warnf(
          "qits-idp's user subjects could not be read; people's names are left out of events: %s",
          failed.getMessage());
    }
  }

  private static boolean isUuid(String subject) {
    try {
      UUID.fromString(subject);
      return subject.length() == 36;
    } catch (IllegalArgumentException notOne) {
      return false;
    }
  }
}
