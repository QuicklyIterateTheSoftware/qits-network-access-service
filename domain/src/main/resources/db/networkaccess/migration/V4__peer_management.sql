-- qits-3503: who keeps a peer's config current. PLATFORM for a joined node (its runner daemon),
-- CLI for the companion of `qits network-access up`, MANUAL for a config a person downloaded.
alter table na_peer add column management text;

-- No stored field tells a CLI companion's device from a phone's: both came through POST /peers
-- with a name and a key. So every device starts MANUAL, and the CLI claims its own row on its
-- next `up` or `status` (POST /peers/{id}/claim), by the peer id in its access.json.
update na_peer set management = case kind when 'NODE' then 'PLATFORM' else 'MANUAL' end;

alter table na_peer alter column management set not null;
alter table na_peer add constraint na_peer_management_check
    check (management in ('PLATFORM', 'CLI', 'MANUAL'));
-- A node is the platform's, and only a node.
alter table na_peer add constraint na_peer_management_kind_check
    check ((kind = 'NODE') = (management = 'PLATFORM'));
