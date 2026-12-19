-- qits-4229: a device qits-onboarding registered for its owner (POST /enrollments). Only such a peer may
-- be handed to another owner (POST /enrollments/{peerId}/owner), when the person who redeemed a PERSON
-- token has registered at qits-idp. Every peer before this was registered by its owner or a node join.
alter table na_peer add column enrolled boolean not null default false;
