-- 폰 서랍: Supabase SQL Editor에 통째로 붙여넣고 Run 하세요. (여러 번 실행해도 안전)

-- 1) 글자/파일 목록 테이블
create table if not exists public.items (
  id         uuid primary key default gen_random_uuid(),
  user_id    uuid not null default auth.uid() references auth.users on delete cascade,
  kind       text not null check (kind in ('text', 'file')),
  text       text,
  name       text,
  size       bigint,
  mime       text,
  path       text,
  device     text,
  created_at timestamptz not null default now()
);
-- 큰 파일은 여러 조각(path.p0, path.p1, ...)으로 나눠 저장. 1이면 조각 없이 path 하나.
alter table public.items add column if not exists parts int not null default 1;
create index if not exists items_user_created on public.items (user_id, created_at desc);

-- 2) 본인 것만 읽고 쓰기
alter table public.items enable row level security;
drop policy if exists "own items" on public.items;
create policy "own items" on public.items
  for all to authenticated
  using (user_id = auth.uid())
  with check (user_id = auth.uid());

-- 3) 실시간 동기화 켜기
do $$ begin
  alter publication supabase_realtime add table public.items;
exception when duplicate_object then null; end $$;

-- 4) 파일 저장소 (비공개)
insert into storage.buckets (id, name, public)
values ('files', 'files', false)
on conflict (id) do nothing;

drop policy if exists "own files select" on storage.objects;
drop policy if exists "own files insert" on storage.objects;
drop policy if exists "own files delete" on storage.objects;
create policy "own files select" on storage.objects for select to authenticated
  using (bucket_id = 'files' and (storage.foldername(name))[1] = auth.uid()::text);
create policy "own files insert" on storage.objects for insert to authenticated
  with check (bucket_id = 'files' and (storage.foldername(name))[1] = auth.uid()::text);
create policy "own files delete" on storage.objects for delete to authenticated
  using (bucket_id = 'files' and (storage.foldername(name))[1] = auth.uid()::text);
