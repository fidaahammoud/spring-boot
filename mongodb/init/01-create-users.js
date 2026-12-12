// MongoDB first-start initialisation (see docs/broker.md §6).
// Run by the official image ONLY when the data volume is empty (/docker-entrypoint-initdb.d),
// connected as the root user created from MONGO_INITDB_ROOT_USERNAME/PASSWORD.
// Passwords come from the container environment (.env), never from this file.

// Application user of order-event-consumer: read/write on its own database only.
db.getSiblingDB('order_events').createUser({
  user: 'order_events_user',
  pwd: process.env.ORDER_EVENTS_DB_PASSWORD,
  roles: [{ role: 'readWrite', db: 'order_events' }],
});

// Read-only monitoring user of mongodb-exporter (Percona): server status, replication and
// per-database/collection statistics.
db.getSiblingDB('admin').createUser({
  user: 'mongodb_exporter',
  pwd: process.env.MONGODB_EXPORTER_PASSWORD,
  roles: [
    { role: 'clusterMonitor', db: 'admin' },
    { role: 'read', db: 'local' },
    { role: 'read', db: 'order_events' },
  ],
});

print('order-events-db: users order_events_user and mongodb_exporter created');
