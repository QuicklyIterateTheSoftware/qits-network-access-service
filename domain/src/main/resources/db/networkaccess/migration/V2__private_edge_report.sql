-- qits-3259: the WireGuard gateway reports itself through PUT /private-edges/{application}, not
-- through an event, and names the networks it routes to peers beyond the edge's own address.

-- The routed networks, IPv4 CIDRs joined by commas in the order reported (10.231.0.0/20). Null
-- when the edge routes nothing beyond its address, which is every row an event wrote.
alter table na_private_edge add column routed_cidrs text;

-- A report has no event: its row carries no event id.
alter table na_private_edge alter column event_id drop not null;
