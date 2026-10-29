-- Demo catalog: two merchants so the "freeze merchant account" chaos scenario only affects one of them.
INSERT INTO product (sku, name, description, merchant_id, price_minor, currency, available) VALUES
  ('ACME-COFFEE-1KG',  'Single-origin coffee beans 1 kg', 'Ethiopia Yirgacheffe, light roast',        'acme',   2499, 'USD', 500),
  ('ACME-GRINDER',     'Burr coffee grinder',             '40 grind settings, conical steel burrs',   'acme',   8900, 'USD', 120),
  ('ACME-KETTLE',      'Gooseneck kettle',                '1 L, temperature control',                 'acme',   6450, 'USD', 150),
  ('ACME-MUG',         'Ceramic mug',                     '350 ml, matte black',                      'acme',   1200, 'USD', 1000),
  ('GLOBEX-HEADPHONES','Noise-cancelling headphones',     '30 h battery, USB-C',                      'globex', 19900, 'USD', 80),
  ('GLOBEX-KEYBOARD',  'Mechanical keyboard',             'Hot-swappable switches, aluminium case',   'globex', 12900, 'USD', 100),
  ('GLOBEX-MOUSE',     'Wireless mouse',                  'Ergonomic, 70 days battery',               'globex', 4900,  'USD', 300),
  ('GLOBEX-LIMITED',   'Limited edition desk mat',        'Only 100 made - used for the overselling demo', 'globex', 2900, 'USD', 100);
