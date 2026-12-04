DELETE FROM public.catalog_periods WHERE kind='DAY' AND starts >= public.catalog_today();
