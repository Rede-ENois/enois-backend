-- Vitrine de blogs (issue #1283): a lista passa a sair pela ultima publicacao de cada blog, nao
-- pela data de criacao. A ordem e calculada na leitura (MAX(blog_posts.published_at) por blog), entao
-- a vitrine reflete post novo sem coluna denormalizada para dessincronizar, e post apagado deixa de
-- contar. Este indice serve a subconsulta de MAX por blog (blog_id ja e prefixo de
-- idx_blog_posts_blog, mas o filtro por published_at e a funcao de agregacao ganham o par explicito
-- em motores que fazem loose index scan). Aditivo e idempotente.
create index if not exists idx_blog_posts_blog_published on blog_posts (blog_id, published_at);