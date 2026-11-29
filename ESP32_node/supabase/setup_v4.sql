-- =============================================================================
--  SUPABASE - CHẠY 1 LẦN TRONG SQL EDITOR (bản v4)
-- =============================================================================

-- 1. Nhật ký: thêm cột thời điểm xảy ra thật (Node S gửi kèm, lấy từ NTP).
--    Khi mất Wi-Fi, log được gửi bù sau nhưng event_time vẫn là lúc xảy ra.
alter table public.system_logs add column if not exists event_time timestamptz;

-- 2. Bảng điều khiển qua Wi-Fi (dòng id = 1): app ghi led1..led4, Node S đọc mỗi 0,7 s.
create table if not exists public.device_states (
  id        int primary key,
  led1      boolean not null default false,
  led2      boolean not null default false,
  led3      boolean not null default false,
  led4      boolean not null default false,
  last_seen timestamptz                      -- Node S báo "còn sống" mỗi 30 s
);
alter table public.device_states add column if not exists last_seen timestamptz;
insert into public.device_states (id) values (1) on conflict (id) do nothing;

-- 3. Cho phép anon key (app + Node S) đọc và cập nhật bảng điều khiển
alter table public.device_states enable row level security;
drop policy if exists "anon read device_states" on public.device_states;
create policy "anon read device_states" on public.device_states
  for select to anon using (true);
drop policy if exists "anon update device_states" on public.device_states;
create policy "anon update device_states" on public.device_states
  for update to anon using (true) with check (true);

-- 4. Hiển thị giờ Việt Nam (UTC+7) thay vì UTC khi xem dữ liệu.
--    Chỉ đổi cách HIỂN THỊ, thời điểm lưu vẫn chính xác. Tải lại trang Supabase sau khi chạy.
alter database postgres set timezone to 'Asia/Ho_Chi_Minh';
