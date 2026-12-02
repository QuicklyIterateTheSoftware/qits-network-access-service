package eu.wohlben.qits.networkaccess.control;

import java.util.Optional;

/**
 * A subject's readable name, for the twin an event carries beside it (qits-2958, epic qits-2909):
 * {@code ownerName} beside {@code ownerUserId}.
 *
 * <ul>
 *   <li>A person's subject is their qits-idp account id, a UUID; the name is that account's
 *       username.
 *   <li>Any other subject (an agent's or a service client's client id, {@code tok-…}) is already
 *       readable and is answered unchanged.
 *   <li>Empty when there is no subject, or the name cannot be had right now. The caller leaves the
 *       twin out and goes on: a missing name never stops an event.
 * </ul>
 *
 * <p>Answered by the service module's qits-idp lookup; this module only declares the need.
 */
public interface UserNames {

  Optional<String> of(String subject);
}
