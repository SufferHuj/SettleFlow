CREATE TABLE merchant (
    id                  UUID         PRIMARY KEY,
    code                VARCHAR(64)  NOT NULL UNIQUE,
    name                VARCHAR(200) NOT NULL,
    currency            VARCHAR(3)   NOT NULL CHECK (currency IN ('USD', 'EUR', 'JPY')),
    interchange_bps     INTEGER      NOT NULL CHECK (interchange_bps BETWEEN 0 AND 10000),
    fixed_fee_minor     BIGINT       NOT NULL CHECK (fixed_fee_minor >= 0),
    rolling_reserve_bps INTEGER      NOT NULL CHECK (rolling_reserve_bps BETWEEN 0 AND 10000),
    payout_threshold    NUMERIC(18, 6) NOT NULL CHECK (payout_threshold >= 0),
    high_value_threshold NUMERIC(18, 6) NOT NULL CHECK (high_value_threshold >= 0),
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE settlement_batch (
    id                   UUID           PRIMARY KEY,
    batch_key            VARCHAR(128)   NOT NULL UNIQUE,
    merchant_id          UUID           NOT NULL REFERENCES merchant(id) ON DELETE CASCADE,
    settlement_date      DATE           NOT NULL,
    currency             VARCHAR(3)     NOT NULL CHECK (currency IN ('USD', 'EUR', 'JPY')),
    status               VARCHAR(32)    NOT NULL CHECK (
        status IN ('INGESTING', 'GATE_FAILED', 'NEEDS_REVIEW', 'READY_FOR_APPROVAL', 'APPROVED', 'SETTLED')
    ),
    expected_event_count INTEGER,
    received_event_count INTEGER        NOT NULL DEFAULT 0,
    gross_captured       NUMERIC(18, 6) NOT NULL DEFAULT 0,
    total_refunds        NUMERIC(18, 6) NOT NULL DEFAULT 0,
    total_chargebacks    NUMERIC(18, 6) NOT NULL DEFAULT 0,
    processing_fees      NUMERIC(18, 6) NOT NULL DEFAULT 0,
    rolling_reserve      NUMERIC(18, 6) NOT NULL DEFAULT 0,
    net_payout           NUMERIC(18, 6) NOT NULL DEFAULT 0,
    payout_decision      VARCHAR(32)    CHECK (
        payout_decision IS NULL OR payout_decision IN ('PAYOUT_SCHEDULED', 'CARRIED_FORWARD', 'DEBIT_REQUIRED')
    ),
    last_adjusted_by     VARCHAR(128),
    approved_by          VARCHAR(128),
    approved_at          TIMESTAMPTZ,
    settled_at           TIMESTAMPTZ,
    created_at           TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    updated_at           TIMESTAMPTZ    NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_settlement_batch_merchant_date
    ON settlement_batch (merchant_id, settlement_date DESC, created_at DESC);
CREATE INDEX idx_settlement_batch_status
    ON settlement_batch (status, settlement_date DESC);

CREATE TABLE acquirer_event (
    id          UUID           PRIMARY KEY,
    batch_key   VARCHAR(128)   NOT NULL,
    merchant_id UUID           NOT NULL REFERENCES merchant(id) ON DELETE CASCADE,
    payment_ref VARCHAR(128)   NOT NULL,
    event_type  VARCHAR(32)    NOT NULL CHECK (event_type IN ('CAPTURE', 'REFUND', 'CHARGEBACK')),
    amount      NUMERIC(18, 6) NOT NULL CHECK (amount > 0),
    currency    VARCHAR(3)     NOT NULL CHECK (currency IN ('USD', 'EUR', 'JPY')),
    occurred_at TIMESTAMPTZ    NOT NULL,
    ingested_at TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_acquirer_event_dedup UNIQUE (batch_key, payment_ref, event_type)
);

CREATE INDEX idx_acquirer_event_batch_key ON acquirer_event (batch_key);
CREATE INDEX idx_acquirer_event_payment_ref ON acquirer_event (payment_ref);

CREATE TABLE ledger_posting (
    id                UUID           PRIMARY KEY,
    merchant_id       UUID           NOT NULL REFERENCES merchant(id) ON DELETE CASCADE,
    payment_ref       VARCHAR(128)   NOT NULL UNIQUE,
    posting_type      VARCHAR(32)    NOT NULL CHECK (posting_type IN ('CAPTURE', 'REFUND', 'CHARGEBACK')),
    amount            NUMERIC(18, 6) NOT NULL CHECK (amount > 0),
    currency          VARCHAR(3)     NOT NULL CHECK (currency IN ('USD', 'EUR', 'JPY')),
    status            VARCHAR(32)    NOT NULL CHECK (status IN ('POSTED', 'REVERSED')),
    source_updated_at TIMESTAMPTZ    NOT NULL,
    ingested_at       TIMESTAMPTZ    NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_ledger_posting_merchant ON ledger_posting (merchant_id);

CREATE TABLE reconciliation_item (
    id                 UUID           PRIMARY KEY,
    batch_id           UUID           NOT NULL REFERENCES settlement_batch(id) ON DELETE CASCADE,
    payment_ref        VARCHAR(128)   NOT NULL,
    event_type         VARCHAR(32)    NOT NULL CHECK (event_type IN ('CAPTURE', 'REFUND', 'CHARGEBACK')),
    currency           VARCHAR(3)     NOT NULL CHECK (currency IN ('USD', 'EUR', 'JPY')),
    match_status       VARCHAR(32)    NOT NULL CHECK (
        match_status IN (
            'MATCHED', 'AMOUNT_MISMATCH', 'TYPE_MISMATCH', 'ACQUIRER_ONLY', 'LEDGER_ONLY', 'ADJUSTED', 'WRITTEN_OFF'
        )
    ),
    acquirer_amount    NUMERIC(18, 6),
    ledger_amount      NUMERIC(18, 6),
    ledger_type        VARCHAR(32),
    ledger_status      VARCHAR(32),
    effective_amount   NUMERIC(18, 6),
    effective_type     VARCHAR(32),
    mismatch_details   JSONB          NOT NULL DEFAULT '{}'::jsonb,
    included_in_totals BOOLEAN        NOT NULL DEFAULT FALSE,
    resolution_action  VARCHAR(32)    CHECK (resolution_action IS NULL OR resolution_action IN ('ADJUST', 'WRITE_OFF')),
    resolved_by        VARCHAR(128),
    resolved_at        TIMESTAMPTZ,
    created_at         TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_reconciliation_item_key UNIQUE (batch_id, payment_ref, event_type)
);

CREATE INDEX idx_reconciliation_item_batch_status
    ON reconciliation_item (batch_id, match_status);
CREATE INDEX idx_reconciliation_item_payment_ref
    ON reconciliation_item (payment_ref);

CREATE TABLE discrepancy_case (
    id                UUID         PRIMARY KEY,
    batch_id          UUID         NOT NULL REFERENCES settlement_batch(id) ON DELETE CASCADE,
    item_id           UUID         NOT NULL REFERENCES reconciliation_item(id) ON DELETE CASCADE,
    reason_code       VARCHAR(64)  NOT NULL,
    status            VARCHAR(32)  NOT NULL CHECK (status IN ('OPEN', 'CLOSED')),
    external_case_id  VARCHAR(128) NOT NULL,
    external_case_url VARCHAR(512) NOT NULL,
    notes             TEXT         NOT NULL DEFAULT '',
    opened_by         VARCHAR(128) NOT NULL,
    closed_by         VARCHAR(128),
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    closed_at         TIMESTAMPTZ
);

CREATE UNIQUE INDEX uq_discrepancy_case_open_item_reason
    ON discrepancy_case (item_id, reason_code)
    WHERE status = 'OPEN';
CREATE INDEX idx_discrepancy_case_batch_status
    ON discrepancy_case (batch_id, status, created_at DESC);

CREATE TABLE idempotency_record (
    scope           VARCHAR(128) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash    VARCHAR(64)  NOT NULL,
    response_status INTEGER      NOT NULL,
    response_body   JSONB        NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (scope, idempotency_key)
);

CREATE TABLE export_job (
    id            UUID         PRIMARY KEY,
    batch_id      UUID         NOT NULL REFERENCES settlement_batch(id) ON DELETE CASCADE,
    status        VARCHAR(32)  NOT NULL CHECK (status IN ('PENDING', 'READY', 'FAILED')),
    file_name     VARCHAR(256) NOT NULL,
    content_type  VARCHAR(128) NOT NULL,
    payload       BYTEA,
    error_message TEXT,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    completed_at  TIMESTAMPTZ
);

CREATE INDEX idx_export_job_batch_created
    ON export_job (batch_id, created_at DESC);

CREATE TABLE batch_audit_log (
    id          BIGSERIAL    PRIMARY KEY,
    batch_id    UUID         NOT NULL REFERENCES settlement_batch(id) ON DELETE CASCADE,
    event_type  VARCHAR(64)  NOT NULL,
    from_status VARCHAR(32),
    to_status   VARCHAR(32),
    actor_id    VARCHAR(128) NOT NULL,
    details     JSONB        NOT NULL DEFAULT '{}'::jsonb,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_batch_audit_log_batch_created
    ON batch_audit_log (batch_id, created_at ASC, id ASC);
