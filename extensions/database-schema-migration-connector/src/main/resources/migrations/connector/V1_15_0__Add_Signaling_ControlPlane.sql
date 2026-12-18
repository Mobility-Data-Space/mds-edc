-- Data Plane SDK control plane store (dataplane-sdk-postgresql: sql/control_plane_schema.sql)
CREATE TABLE IF NOT EXISTS control_planes
(
    id              VARCHAR     PRIMARY KEY,
    endpoint        VARCHAR,
    auth            JSON
);
