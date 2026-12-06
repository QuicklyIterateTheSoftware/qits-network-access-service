-- qits-3259: the routed networks the peer's last served config carried (its config, app config,
-- tunnel answer or join answer), joined by commas; null for none. The peer's config is current
-- while this equals the edge's routed_cidrs, so a peer that must import again can be named.
alter table na_peer add column config_routed_cidrs text;
