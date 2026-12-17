#!/usr/bin/env bash
# Compare source and target of the lab: row counts and a checksum over the content of every table.
set -euo pipefail
sql="select string_agg(t || ' ' || n || ' ' || h, E'\n' order by t) from (
  select 'app_user' t, count(*) n, coalesce(md5(string_agg(x::text, '|' order by id)), '-') h from app_user x union all
  select 'mailbox', count(*), coalesce(md5(string_agg(x::text, '|' order by user_id)), '-') from mailbox x union all
  select 'folder', count(*), coalesce(md5(string_agg(x::text, '|' order by id)), '-') from folder x union all
  select 'label', count(*), coalesce(md5(string_agg(x::text, '|' order by id)), '-') from label x union all
  select 'message', count(*), coalesce(md5(string_agg(x::text, '|' order by id)), '-') from message x union all
  select 'message_recipient', count(*), coalesce(md5(string_agg(x::text, '|' order by id)), '-') from message_recipient x union all
  select 'message_label', count(*), coalesce(md5(string_agg(x::text, '|' order by message_id, label_id)), '-') from message_label x union all
  select 'attachment', count(*), coalesce(md5(string_agg(md5(x::text), '|' order by id)), '-') from attachment x) z"
src="$(docker exec migration-lab-pg-src-1 psql -U postgres -d mailbox -At -c "$sql")"
tgt="$(docker exec migration-lab-pg-tgt-1 psql -U postgres -d mailbox -At -c "$sql")"
if [ "$src" = "$tgt" ]; then echo "EQUAL"; echo "$src"; else echo "DIFFERENT"; diff <(echo "$src") <(echo "$tgt") || true; fi
