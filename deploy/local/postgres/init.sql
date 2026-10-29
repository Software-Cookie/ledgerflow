-- One Postgres instance, one database per service ("database per service" pattern).
-- No service can join across another service's tables; they integrate only through events and APIs.
CREATE DATABASE orders;
CREATE DATABASE inventory;
CREATE DATABASE payments;
CREATE DATABASE ledger;
CREATE DATABASE notifications;
CREATE DATABASE query;
