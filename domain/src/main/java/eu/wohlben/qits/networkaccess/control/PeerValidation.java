package eu.wohlben.qits.networkaccess.control;

import java.util.Base64;
import java.util.regex.Pattern;

/**
 * What a peer's name and public key must be; anything else is a 400.
 *
 * <ul>
 *   <li>A name is a DNS label: {@code ^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$}.
 *   <li>A public key is 44 characters of base64 that decode to 32 bytes, a Curve25519 key as
 *       {@code wg genkey | wg pubkey} prints it.
 * </ul>
 */
public final class PeerValidation {

  static final Pattern NAME = Pattern.compile("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$");

  /**
   * An owner: a token's {@code sub} — an idp user id (a UUID) for a person, a client id for a desk
   * or a service. Printable, no blanks, at most 128.
   */
  static final Pattern OWNER = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:@-]{0,127}$");

  private PeerValidation() {}

  /** Whether {@code name} is a DNS label, without refusing it. */
  public static boolean isName(String name) {
    return name != null && NAME.matcher(name).matches();
  }

  /** The name, or a 400 naming the rule. */
  public static String name(String name) {
    if (name == null || !NAME.matcher(name).matches()) {
      throw NetworkAccessException.badRequest(
          "name must be a DNS label: lower-case letters, digits and inner dashes, at most 63");
    }
    return name;
  }

  /** The owner's id, or a 400 naming the rule (qits-4229: an owner a caller names). */
  public static String owner(String owner) {
    if (owner == null || !OWNER.matcher(owner).matches()) {
      throw NetworkAccessException.badRequest(
          "ownerUserId must be a user or client id: letters, digits and . _ : @ -, at most 128");
    }
    return owner;
  }

  /** The public key, or a 400 that never echoes it. */
  public static String publicKey(String key) {
    if (key == null || key.length() != 44) {
      throw NetworkAccessException.badRequest(
          "publicKey must be 44 characters of base64 (a 32-byte WireGuard public key)");
    }
    byte[] decoded;
    try {
      decoded = Base64.getDecoder().decode(key);
    } catch (IllegalArgumentException e) {
      throw NetworkAccessException.badRequest("publicKey is not base64");
    }
    if (decoded.length != 32) {
      throw NetworkAccessException.badRequest("publicKey must decode to 32 bytes");
    }
    return key;
  }
}
