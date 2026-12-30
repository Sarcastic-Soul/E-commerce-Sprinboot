-- True for an order of one product that skipped the cart, so paying for it leaves the
-- cart alone; empty otherwise. Without a default, as Aurora DSQL cannot add one.
alter table orders add column buy_now boolean;
