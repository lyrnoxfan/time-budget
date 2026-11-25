CREATE TABLE device_app_catalog(device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE, pkg TEXT NOT NULL, label TEXT NOT NULL, PRIMARY KEY(device_id,pkg));
CREATE INDEX device_app_catalog_label ON device_app_catalog(device_id,label);
