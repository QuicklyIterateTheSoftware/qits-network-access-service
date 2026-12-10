-- qits-3261: the private edge is retired and nothing reads its PrivateEdgeAnnounced any more. The rows
-- its announcements wrote (the only rows with an event id) go, so no config or tunnel answer can render
-- against it. A row an edge reported through PUT /private-edges/{application}, the gateway's, stays.
delete from na_private_edge where event_id is not null;
