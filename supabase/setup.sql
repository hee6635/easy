/* 폰 서랍: Supabase SQL Editor에 통째로 붙여넣고 Run 하세요. (여러 번 실행해도 안전) */
/* 로그인 없이 "연결 코드"로 같은 서랍에 들어가는 방식. 폰마다 익명 로그인을 씁니다. */

create extension if not exists pgcrypto with schema extensions;

/* 1) 서랍 · 서랍에 연결된 폰 */
create table if not exists public.drawers (
  id         uuid primary key default gen_random_uuid(),
  code_hash  text not null unique, /* 코드로 찾기 */
  code       text, /* 서랍 멤버만 함수로 받음 (계정 로그인한 새 폰이 QR을 다시 만들 수 있게) */
  created_at timestamptz not null default now()
);
create table if not exists public.members (
  drawer_id  uuid not null references public.drawers on delete cascade,
  user_id    uuid not null default auth.uid() references auth.users on delete cascade,
  joined_at  timestamptz not null default now(),
  primary key (drawer_id, user_id)
);
alter table public.drawers add column if not exists code text;
alter table public.drawers enable row level security; /* 정책 없음 = 직접 못 읽음 (함수로만) */
alter table public.members enable row level security;
drop policy if exists "see own membership" on public.members;
create policy "see own membership" on public.members for select to authenticated using (user_id = auth.uid());

/* 2) 글자/파일 목록 */
create table if not exists public.items (
  id         uuid primary key default gen_random_uuid(),
  drawer_id  uuid references public.drawers on delete cascade,
  kind       text not null check (kind in ('text', 'file')),
  text       text,
  name       text,
  size       bigint,
  mime       text,
  path       text,
  parts      int not null default 1, /* 큰 파일은 path.p0, path.p1 … 조각으로 저장 */
  device     text,
  created_at timestamptz not null default now()
);
/* 예전 버전(이메일 로그인)으로 만든 표가 있어도 맞춰 줌 */
alter table public.items add column if not exists drawer_id uuid references public.drawers on delete cascade;
alter table public.items add column if not exists parts int not null default 1;
do $$ begin
  alter table public.items alter column user_id drop not null;
exception when undefined_column then null; end $$;
create index if not exists items_drawer_created on public.items (drawer_id, created_at desc);

alter table public.items enable row level security;
drop policy if exists "own items" on public.items;
drop policy if exists "drawer items" on public.items;
create policy "drawer items" on public.items
  for all to authenticated
  using (drawer_id in (select drawer_id from public.members where user_id = auth.uid()))
  with check (drawer_id in (select drawer_id from public.members where user_id = auth.uid()));

/* 3) 서랍 만들기 · 코드로 들어가기 (한 폰은 서랍 하나) */
create or replace function public.create_drawer() returns json
language plpgsql security definer set search_path = public, extensions as $$
declare c text; d uuid;
begin
  if auth.uid() is null then raise exception 'not signed in'; end if;
  c := encode(gen_random_bytes(16), 'hex');
  insert into drawers (code_hash, code) values (encode(digest(c, 'sha256'), 'hex'), c) returning id into d;
  delete from members where user_id = auth.uid();
  insert into members (drawer_id, user_id) values (d, auth.uid());
  return json_build_object('drawer', d, 'code', c);
end $$;

create or replace function public.join_drawer(code text) returns uuid
language plpgsql security definer set search_path = public, extensions as $$
declare d uuid;
begin
  if auth.uid() is null then raise exception 'not signed in'; end if;
  select id into d from drawers where code_hash = encode(digest(lower(trim(join_drawer.code)), 'sha256'), 'hex');
  if d is null then raise exception 'bad code'; end if;
  update drawers set code = lower(trim(join_drawer.code)) where id = d and drawers.code is null;
  delete from members where user_id = auth.uid() and drawer_id <> d;
  insert into members (drawer_id, user_id) values (d, auth.uid()) on conflict do nothing;
  return d;
end $$;

/* 계정으로 로그인한 폰: 그 계정의 서랍 찾기 */
create or replace function public.my_drawer() returns json
language sql stable security definer set search_path = public as $$
  select json_build_object('drawer', m.drawer_id, 'code', d.code)
  from members m join drawers d on d.id = m.drawer_id
  where m.user_id = auth.uid()
  order by m.joined_at desc limit 1
$$;

revoke all on function public.my_drawer() from public, anon;
grant execute on function public.my_drawer() to authenticated;
revoke all on function public.create_drawer() from public, anon;
revoke all on function public.join_drawer(text) from public, anon;
grant execute on function public.create_drawer() to authenticated;
grant execute on function public.join_drawer(text) to authenticated;

/* 새 프로젝트는 "새 표에 API 권한 자동 주기"가 꺼져 있어서 직접 줌 (어떤 줄을 볼 수 있는지는 위 보안 규칙이 정함) */
grant usage on schema public to authenticated;
grant select, insert, update, delete on public.items to authenticated;
grant select on public.members to authenticated;
revoke all on public.drawers from anon, authenticated;
revoke all on public.items, public.members from anon;

/* 3-2) 6자리 연결 번호: 카메라 · 긴 링크가 불편한 기기(크레마 등)용. 10분만, 한 번만 쓸 수 있다 */
create table if not exists public.pins (
  pin        text primary key,
  drawer_id  uuid not null references public.drawers on delete cascade,
  expires_at timestamptz not null
);
create table if not exists public.pin_tries (
  user_id uuid not null,
  at      timestamptz not null default now()
);
alter table public.pins enable row level security;      /* 정책 없음 = 함수로만 */
alter table public.pin_tries enable row level security;
revoke all on public.pins, public.pin_tries from anon, authenticated;

create or replace function public.make_pin() returns json
language plpgsql security definer set search_path = public, extensions as $$
declare d uuid; p text; i int := 0;
begin
  select drawer_id into d from members where user_id = auth.uid() order by joined_at desc limit 1;
  if d is null then raise exception 'no drawer'; end if;
  delete from pins where expires_at < now() or drawer_id = d;
  loop
    p := lpad(((('x' || encode(gen_random_bytes(4), 'hex'))::bit(32)::bigint) % 1000000)::text, 6, '0');
    exit when not exists (select 1 from pins where pins.pin = p);
    i := i + 1;
    if i > 20 then raise exception 'busy'; end if;
  end loop;
  insert into pins (pin, drawer_id, expires_at) values (p, d, now() + interval '10 minutes');
  return json_build_object('pin', p, 'expires_in', 600);
end $$;

/* 틀린 번호는 오류 대신 결과로 돌려준다(오류를 내면 시도 기록까지 취소돼서). 10분에 10번까지 */
create or replace function public.join_by_pin(pin text) returns json
language plpgsql security definer set search_path = public, extensions as $$
declare d uuid; c text; n int;
begin
  if auth.uid() is null then raise exception 'not signed in'; end if;
  delete from pin_tries where at < now() - interval '10 minutes';
  select count(*) into n from pin_tries where user_id = auth.uid();
  if n >= 10 then return json_build_object('error', 'too many tries'); end if;
  select p.drawer_id into d from pins p where p.pin = trim(join_by_pin.pin) and p.expires_at > now();
  if d is null then
    insert into pin_tries (user_id) values (auth.uid());
    return json_build_object('error', 'bad pin');
  end if;
  delete from pins where pins.pin = trim(join_by_pin.pin);
  select drawers.code into c from drawers where id = d;
  delete from members where user_id = auth.uid() and drawer_id <> d;
  insert into members (drawer_id, user_id) values (d, auth.uid()) on conflict do nothing;
  return json_build_object('drawer', d, 'code', c);
end $$;

revoke all on function public.make_pin() from public, anon;
revoke all on function public.join_by_pin(text) from public, anon;
grant execute on function public.make_pin() to authenticated;
grant execute on function public.join_by_pin(text) to authenticated;

/* 4) 실시간 동기화 켜기 */
do $$ begin
  alter publication supabase_realtime add table public.items;
exception when duplicate_object then null; end $$;

/* 5) 파일 저장소 (비공개). 경로 첫 폴더 = 서랍 번호 */
insert into storage.buckets (id, name, public)
values ('files', 'files', false)
on conflict (id) do nothing;

drop policy if exists "own files select" on storage.objects;
drop policy if exists "own files insert" on storage.objects;
drop policy if exists "own files delete" on storage.objects;
drop policy if exists "drawer files select" on storage.objects;
drop policy if exists "drawer files insert" on storage.objects;
drop policy if exists "drawer files delete" on storage.objects;
create policy "drawer files select" on storage.objects for select to authenticated
  using (bucket_id = 'files' and (storage.foldername(name))[1] in (select drawer_id::text from public.members where user_id = auth.uid()));
create policy "drawer files insert" on storage.objects for insert to authenticated
  with check (bucket_id = 'files' and (storage.foldername(name))[1] in (select drawer_id::text from public.members where user_id = auth.uid()));
create policy "drawer files delete" on storage.objects for delete to authenticated
  using (bucket_id = 'files' and (storage.foldername(name))[1] in (select drawer_id::text from public.members where user_id = auth.uid()));
