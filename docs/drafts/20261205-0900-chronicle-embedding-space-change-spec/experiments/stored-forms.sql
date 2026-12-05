-- The two stored forms of a vector in pgvector, as they bear on the owner's open question Q439 (section 11, O5):
-- the bytes of a value, and that the functions the search statements use exist for the 2-byte form.
SELECT extversion AS pgvector FROM pg_extension WHERE extname='vector';
SELECT d AS dimensions,
  pg_column_size((SELECT array_agg(0.5::real) FROM generate_series(1,d))::vector) AS bytes_4_byte_form,
  pg_column_size((SELECT array_agg(0.5::real) FROM generate_series(1,d))::halfvec) AS bytes_2_byte_form
FROM (VALUES(768),(256),(128)) v(d);
SELECT vector_dims('[3,4]'::halfvec) AS dims_of_2_byte,l2_normalize('[3,4]'::halfvec) AS normalized_2_byte,
  '[3,4]'::halfvec <=> '[4,3]'::halfvec AS cosine_distance_2_byte,pg_typeof(l2_normalize('[3,4]'::halfvec)) AS type;
-- A column has one type: a value of the other form is cast on assignment, and so stored in the column's form.
CREATE TEMP TABLE x_forms(v vector,h halfvec);
INSERT INTO x_forms VALUES((SELECT array_agg(0.5::real) FROM generate_series(1,256))::halfvec,(SELECT array_agg(0.5::real) FROM generate_series(1,256))::vector);
SELECT pg_typeof(v) AS column_v,pg_column_size(v) AS bytes_v,pg_typeof(h) AS column_h,pg_column_size(h) AS bytes_h FROM x_forms;
