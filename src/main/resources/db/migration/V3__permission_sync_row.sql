-- The gateway's sync deletes every Keycloak realm role that has no api_permissions row. This row keeps
-- the realm role permission-sync, which this service needs to call the sync, alive. It opens nothing:
-- the gateway checks rows only on its routes, and /api/permissions is the gateway's own endpoint.
INSERT INTO api_permissions (permission_name, http_method, uri_pattern, description, resource_category)
SELECT 'permission-sync', 'POST', '/api/permissions/sync-to-keycloak',
       'Lets cce-admin-service run the gateway''s permission sync; keeps this realm role alive through the sync',
       'Gateway'
WHERE NOT EXISTS (SELECT 1 FROM api_permissions
                  WHERE permission_name = 'permission-sync' AND http_method = 'POST'
                    AND uri_pattern = '/api/permissions/sync-to-keycloak');
