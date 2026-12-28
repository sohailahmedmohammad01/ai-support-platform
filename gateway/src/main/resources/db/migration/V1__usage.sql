-- One row for each request: who asked, who answered, what it cost and how long it took.
create table usage (
  id            bigint generated always as identity primary key,
  at            timestamptz not null,
  shop          text        not null,
  route         text        not null,
  provider      text,
  outcome       text        not null,
  tries         int         not null,
  input_tokens  bigint      not null,
  output_tokens bigint      not null,
  cost_micros   bigint      not null,
  first_ms      bigint,
  total_ms      bigint      not null
);
create index usage_shop_at on usage (shop, at);
