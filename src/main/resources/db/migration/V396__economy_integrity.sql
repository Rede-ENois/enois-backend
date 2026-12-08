-- Economia das faíscas: integridade da contestação e identificação da emissão.
--
-- 1) Una contestação por transferência. A aplicação já checa (existsByEntryRef) e, desde a
--    correção, a decisão exige state=OPEN; a constraint fecha a janela entre duas aberturas
--    simultâneas. Antes de criar a constraint, desmarca duplicatas abertas que tivessem sobrado
--    (mantém a mais antiga OPEN; as outras viram REJECTED com nota de auditoria, sem apagar nada).
update coin_disputes
   set state = 'REJECTED',
       review_note = 'Duplicata de contestação fechada pela migração V396 (mantida a mais antiga).',
       reviewed_at = current_timestamp
 where state = 'OPEN'
   and exists (select 1
                 from (select entry_ref, min(created_at) as first_at
                         from coin_disputes
                        where state = 'OPEN'
                        group by entry_ref
                       having count(*) > 1) dup
                where dup.entry_ref = coin_disputes.entry_ref
                  and coin_disputes.created_at > dup.first_at);

create unique index if not exists uk_coin_disputes_entry_ref on coin_disputes (entry_ref);
create index if not exists idx_coin_disputes_state_created on coin_disputes (state, created_at);

-- 2) Origem da emissão no ledger. `source` é redundante com `kind` (kind='reward'), mas deixa o
--    motor de distribuição (RBU, RPA, passivos) consultável sem varredura por prefixo. NULL
--    significa "lançamento anterior a esta migração" — não é reescrito, o histórico fica como está.
alter table coin_entries add column if not exists source varchar(24) null;
create index if not exists idx_coin_entries_source on coin_entries (source, created_at);