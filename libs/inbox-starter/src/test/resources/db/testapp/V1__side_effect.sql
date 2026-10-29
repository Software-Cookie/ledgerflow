CREATE TABLE side_effect (
    id       BIGSERIAL PRIMARY KEY,
    order_id UUID NOT NULL,
    event_id UUID NOT NULL
);
