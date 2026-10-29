CREATE TABLE widget (
    id       BIGSERIAL PRIMARY KEY,
    order_id UUID   NOT NULL,
    version  BIGINT NOT NULL
);
