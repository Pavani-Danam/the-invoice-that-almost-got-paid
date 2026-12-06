CREATE DATABASE IF NOT EXISTS smartdocs_invoices
  CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;

USE smartdocs_invoices;

CREATE TABLE IF NOT EXISTS upload_batches (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    batch_name VARCHAR(255) NOT NULL,
    total_files INT NOT NULL DEFAULT 0,
    uploaded_files INT NOT NULL DEFAULT 0,
    processed_files INT NOT NULL DEFAULT 0,
    failed_files INT NOT NULL DEFAULT 0,
    status VARCHAR(32) NOT NULL DEFAULT 'IN_PROGRESS',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS invoices (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    batch_id BIGINT NULL,
    original_filename VARCHAR(255) NOT NULL,
    stored_filename VARCHAR(255) NOT NULL,
    file_sha256 CHAR(64) NOT NULL,
    file_size_bytes BIGINT NOT NULL,
    processing_status VARCHAR(32) NOT NULL DEFAULT 'QUEUED',
    validation_outcome VARCHAR(40) NOT NULL DEFAULT 'PENDING',
    review_status VARCHAR(40) NOT NULL DEFAULT 'NOT_REVIEWED',
    payment_status VARCHAR(40) NOT NULL DEFAULT 'EXTERNAL_NOT_CONNECTED',
    extraction_source VARCHAR(32) NULL,
    vendor_name VARCHAR(255) NULL,
    invoice_number VARCHAR(100) NULL,
    invoice_date DATE NULL,
    due_date DATE NULL,
    currency VARCHAR(10) NULL,
    po_number VARCHAR(100) NULL,
    bill_to TEXT NULL,
    ship_to TEXT NULL,
    subtotal DECIMAL(15, 2) NULL,
    tax_amount DECIMAL(15, 2) NULL,
    tax_rate DECIMAL(6, 3) NULL,
    discount_amount DECIMAL(15, 2) NULL,
    total_amount DECIMAL(15, 2) NULL,
    raw_extracted_text LONGTEXT NULL,
    error_message TEXT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_invoices_batch FOREIGN KEY (batch_id) REFERENCES upload_batches(id) ON DELETE SET NULL,
    INDEX idx_invoices_sha256 (file_sha256),
    INDEX idx_invoices_vendor_inv (vendor_name, invoice_number),
    INDEX idx_invoices_status (processing_status, validation_outcome, review_status)
);

CREATE TABLE IF NOT EXISTS invoice_line_items (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    invoice_id BIGINT NOT NULL,
    line_number INT NOT NULL,
    description VARCHAR(500) NULL,
    quantity DECIMAL(15, 4) NULL,
    unit_price DECIMAL(15, 4) NULL,
    line_amount DECIMAL(15, 2) NULL,
    CONSTRAINT fk_line_items_invoice FOREIGN KEY (invoice_id) REFERENCES invoices(id) ON DELETE CASCADE,
    INDEX idx_line_items_invoice (invoice_id)
);

CREATE TABLE IF NOT EXISTS validation_issues (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    invoice_id BIGINT NOT NULL,
    rule_code VARCHAR(50) NOT NULL,
    severity VARCHAR(20) NOT NULL DEFAULT 'WARNING',
    field_name VARCHAR(100) NULL,
    what_was_found TEXT NOT NULL,
    why_it_matters TEXT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_issues_invoice FOREIGN KEY (invoice_id) REFERENCES invoices(id) ON DELETE CASCADE,
    INDEX idx_issues_invoice (invoice_id)
);

CREATE TABLE IF NOT EXISTS review_decisions (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    invoice_id BIGINT NOT NULL,
    decision VARCHAR(40) NOT NULL,
    reviewer_name VARCHAR(120) NOT NULL,
    notes TEXT NULL,
    decided_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_reviews_invoice FOREIGN KEY (invoice_id) REFERENCES invoices(id) ON DELETE CASCADE,
    INDEX idx_reviews_invoice (invoice_id)
);
