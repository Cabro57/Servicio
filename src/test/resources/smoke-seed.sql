-- Repository duman testi tohum verisi: zaman damgaları uygulamanın yazdığı ISO biçiminde ('T' ayraçlı)
-- Repository duman testi tohum verisi (migration'ların eklediği varsayılan kayıtların üstüne: tür 1-4, marka 1-8, depo 1, kategori 1): iki lehçede de geçerli ortak SQL (açık id'ler, metin tarihler).
INSERT INTO users (id, name, surname, email, password, created_at) VALUES (1, 'Ali', 'Usta', 'a@b.c', 'x', '2026-12-01T09:00:00');
INSERT INTO warehouses (id, name, is_default, is_active, sort_order) VALUES (2, 'Yedek', 0, 1, 1);
INSERT INTO customers (id, customer_type, business_name, first_name, last_name, identity_no, tax_number, phone_number_1, email, created_at, updated_at)
VALUES (1, 'BIREYSEL', NULL, 'Ayşe', 'Yılmaz', '11111111111', NULL, '+905551112233', 'a@x.com', '2026-12-01T10:00:00', '2026-12-01T10:00:00'),
       (2, 'KURUMSAL', 'Acme Ltd', 'Mehmet', 'Demir', NULL, '1234567890', '+905559998877', NULL, '2026-12-02T11:00:00', '2026-12-02T11:00:00');
INSERT INTO suppliers (id, name, business_name, phone, role, created_at, updated_at) VALUES (1, 'Tedarikçi', 'Tedarik AŞ', '555', 'SUPPLIER', '2026-12-01T10:00:00', '2026-12-01T10:00:00');
INSERT INTO parts (id, barcode, name, supplier_id, warehouse_id, purchase_price, sale_price, min_stock_level, category_id, created_at, updated_at)
VALUES (1, 'B1', 'iPhone ekran', 1, 1, 100.00, 180.25, 2, 1, '2026-12-01T10:00:00', '2026-12-01T10:00:00');
INSERT INTO products (id, barcode, name, brand, category_id, purchase_price, sale_price, supplier_id, created_at, updated_at)
VALUES (1, 'P1', 'Kılıf', 'X', 1, 10.00, 25.00, 1, '2026-12-01T10:00:00', '2026-12-01T10:00:00');
INSERT INTO devices (id, device_type_id, brand_id, model, serial_no, created_at, updated_at)
VALUES (1, 1, 1, 'iPhone 13', 'SN1', '2026-12-01T10:00:00', '2026-12-01T10:00:00'),
       (2, 3, 8, 'XPS 13', 'SN2', '2026-12-01T10:00:00', '2026-12-01T10:00:00');
INSERT INTO work_orders (id, customer_id, device_id, reported_fault, service_status, created_at, updated_at)
VALUES (1, 1, 1, 'Ekran kırık', 'READY', '2026-12-01T10:00:00', '2026-12-05T10:00:00'),
       (2, 2, 2, 'Açılmıyor', 'DELIVERED', '2026-11-20T10:00:00', '2026-11-25T10:00:00');
INSERT INTO work_order_items (id, service_id, item_type, source_type, part_id, labor_id, item_name, quantity, purchase_price, unit_price, tax_rate, warehouse_id, created_at)
VALUES (1, 1, 'PART', 'PRESET', 1, NULL, 'iPhone ekran', 1, 100.00, 180.25, 0, 1, '2026-12-01T10:00:00'),
       (2, 1, 'LABOR', 'PRESET', NULL, 1, 'Ekran değişimi', 1, 0, 250.50, 0, NULL, '2026-12-01T10:00:00');
INSERT INTO work_order_notes (id, service_id, technician_id, note, created_at) VALUES (1, 1, 1, 'Not', '2026-12-01T11:00:00');
INSERT INTO work_order_status_history (work_order_id, status, changed_at, created_at) VALUES
 (1, 'ACCEPTED', '2026-12-01T10:00:00', '2026-12-01T10:00:00'), (1, 'UNDER_REPAIR', '2026-12-02T10:00:00', '2026-12-02T10:00:00'),
 (1, 'READY', '2026-12-05T10:00:00', '2026-12-05T10:00:00'), (2, 'ACCEPTED', '2026-11-20T10:00:00', '2026-11-20T10:00:00'),
 (2, 'DELIVERED', '2026-11-25T10:00:00', '2026-11-25T10:00:00');
INSERT INTO stock_movements (id, part_id, warehouse_id, quantity, type, reference_type, unit_cost, created_at) VALUES
 (1, 1, 1, 10, 'IN', 'ADJUSTMENT', 100.00, '2026-12-01T10:00:00'), (2, 1, 1, -1, 'OUT', 'WORK_ORDER', NULL, '2026-12-01T10:30:00');
INSERT INTO product_stock_movements (id, product_id, quantity, type, reference_type, warehouse_id, unit_cost, created_at) VALUES
 (1, 1, 5, 'IN', 'ADJUSTMENT', 1, 10.00, '2026-12-01T10:00:00');
INSERT INTO sales (id, customer_id, type, parent_sale_id, sale_date, subtotal, total_amount, created_at, updated_at) VALUES
 (1, 1, 'SALE', NULL, '2026-12-03T12:00:00', 50.00, 50.00, '2026-12-03T12:00:00', '2026-12-03T12:00:00'),
 (2, 1, 'RETURN', 1, '2026-12-04T12:00:00', 25.00, 25.00, '2026-12-04T12:00:00', '2026-12-04T12:00:00');
INSERT INTO sale_items (id, sale_id, product_id, item_name, quantity, purchase_price, unit_price, line_total, source_sale_item_id, warehouse_id, created_at) VALUES
 (1, 1, 1, 'Kılıf', 2, 10.00, 25.00, 50.00, NULL, 1, '2026-12-03T12:00:00'),
 (2, 2, 1, 'Kılıf', 1, 10.00, 25.00, 25.00, 1, 1, '2026-12-04T12:00:00');
INSERT INTO payments (id, customer_id, amount, payment_type, payment_date, created_at) VALUES
 (1, 1, 50.00, 'CASH', '2026-12-03T12:05:00', '2026-12-03T12:05:00'), (2, NULL, 10.00, 'CREDIT_CARD', '2026-12-03T13:00:00', '2026-12-03T13:00:00');
INSERT INTO payment_allocations (id, payment_id, target_type, target_id, amount, created_at) VALUES (1, 1, 'SALE', 1, 50.00, '2026-12-03T12:05:00');
INSERT INTO device_access_credentials (id, work_order_id, access_type, secret_encrypted, set_at, created_at) VALUES (1, 1, 'PIN', 'enc', '2026-12-01T10:00:00', '2026-12-01T10:00:00');
INSERT INTO device_transactions (id, device_id, type, customer_id, transaction_date, price, created_at, updated_at) VALUES (1, 2, 'PURCHASE', 2, '2026-11-01T10:00:00', 5000.00, '2026-11-01T10:00:00', '2026-11-01T10:00:00');
INSERT INTO device_loans (id, device_id, customer_id, direction, given_at, due_at, deposit, created_at, updated_at) VALUES (1, 2, 1, 'OUT', '2026-12-06T10:00:00', '2026-12-10T10:00:00', 100.00, '2026-12-06T10:00:00', '2026-12-06T10:00:00');
INSERT INTO app_settings (key, value) VALUES ('barcode_prefix', 'X');
INSERT INTO business_profile (id, business_name) VALUES (1, 'Servis');
-- Migration'ların CURRENT_TIMESTAMP ile eklediği kayıtların zamanı iki veritabanında aynı olsun
UPDATE labors SET created_at = '2026-12-01T00:00:00', updated_at = '2026-12-01T00:00:00';
UPDATE document_templates SET created_at = '2026-12-01T00:00:00', updated_at = '2026-12-01T00:00:00';
