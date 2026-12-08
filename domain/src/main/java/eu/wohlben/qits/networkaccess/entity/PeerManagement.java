package eu.wohlben.qits.networkaccess.entity;

/**
 * Who keeps a peer's config current (qits-3503). Set when the peer is made; only {@code MANUAL}
 * becomes {@code CLI}, when the qits CLI claims a device it registered before the field existed.
 */
public enum PeerManagement {
  /** A joined node: its runner daemon fetches each new config itself. */
  PLATFORM,
  /** The companion of {@code qits network-access up}: the CLI brings it onto each new config. */
  CLI,
  /** A config a person downloaded, for example for a phone: a person must download it again. */
  MANUAL
}
