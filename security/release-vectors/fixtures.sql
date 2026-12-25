-- Seed data for the throwaway Nod of the release check (GATE-8.3). Load with
--   psql -v ON_ERROR_STOP=1 < fixtures.sql
-- once Nod has made its tables. Fixed UUIDs and times; every INSERT names the
-- columns it fills; ON CONFLICT DO NOTHING keeps a second load harmless.
-- All texts are invented and use example.org; no real names or companies.
--
-- The rows are the ones Nod 0.10.15 writes for:
--   001/002  an owner's message and its answer, with a reaction
--   003      an approval card (approvals 501) of a task (tasks 602)
--   007/005  the start of a task (tasks 601) and its progress
--   011      a task's (tasks 603) question for a security code (vault_payments 801)
--   004      a question with choices in the chat
--   006      a message of a scheduled run (schedules 701)
-- Only the newest turn of a session can wait (src/server/turn-chain.ts:13-17), and a task has a
-- session of its own. So the approval, the code and the question all wait at once.
-- The payment's card is missing: Nod seals cards with a key that it makes itself. So
-- /api/payment-requests/<id>/status says "expired", while /api/state lists the request.

-- up.sh's readiness probe has made the owner's one unarchived thread (a
-- partial unique index allows no second one); it gets the fixed id the
-- vectors use. Nothing references the thread yet at this point.
UPDATE threads
SET id = '00000000-0000-4000-8000-000000000201',
    created_at = '2026-12-01T09:00:00Z', updated_at = '2026-12-01T09:00:00Z'
WHERE owner_id = 'local-development' AND archived_at IS NULL
  AND id <> '00000000-0000-4000-8000-000000000201';

INSERT INTO threads (id, owner_id, created_at, updated_at) VALUES
  ('00000000-0000-4000-8000-000000000201', 'local-development',
   '2026-12-01T09:00:00Z', '2026-12-01T09:00:00Z')
ON CONFLICT (id) DO NOTHING;

INSERT INTO turns
  (id, owner_id, thread_id, session_id, source, message_id, prompt, status, waiting_reason, created_at, started_at, finished_at, parent_turn_id, background)
VALUES
  ('00000000-0000-4000-8000-000000000101', 'local-development', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000201', 'user', '00000000-0000-4000-8000-000000000001', 'Please summarize the call notes.', 'succeeded', NULL, '2026-12-01T10:00:00Z', '2026-12-01T10:00:00Z', '2026-12-01T10:00:06Z', NULL, false),
  ('00000000-0000-4000-8000-000000000102', 'local-development', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000201', 'user', '00000000-0000-4000-8000-000000000012', 'Send me a summary of the call notes every Monday.', 'succeeded', NULL, '2026-12-01T10:05:00Z', '2026-12-01T10:05:00Z', '2026-12-01T10:05:03Z', NULL, false),
  ('00000000-0000-4000-8000-000000000103', 'local-development', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000602', 'task', '00000000-0000-4000-8000-000000000012', 'Send me a summary of the call notes every Monday.', 'waiting', 'approval', '2026-12-01T10:05:03Z', '2026-12-01T10:05:03Z', '2026-12-01T10:05:06Z', '00000000-0000-4000-8000-000000000102', true),
  ('00000000-0000-4000-8000-000000000106', 'local-development', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000201', 'user', '00000000-0000-4000-8000-000000000013', 'Put the call notes of this week into a digest and send it to me.', 'succeeded', NULL, '2026-12-01T10:08:00Z', '2026-12-01T10:08:00Z', '2026-12-01T10:08:06Z', NULL, false),
  ('00000000-0000-4000-8000-000000000107', 'local-development', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000601', 'task', '00000000-0000-4000-8000-000000000013', 'Put the call notes of this week into a digest and send it to me.', 'succeeded', NULL, '2026-12-01T10:08:10Z', '2026-12-01T10:08:10Z', '2026-12-01T10:08:30Z', '00000000-0000-4000-8000-000000000106', true),
  ('00000000-0000-4000-8000-000000000110', 'local-development', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000201', 'user', '00000000-0000-4000-8000-000000000015', 'Pay the example.org order.', 'succeeded', NULL, '2026-12-01T10:09:00Z', '2026-12-01T10:09:00Z', '2026-12-01T10:09:03Z', NULL, false),
  ('00000000-0000-4000-8000-000000000111', 'local-development', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000603', 'task', '00000000-0000-4000-8000-000000000015', 'Pay the example.org order.', 'waiting', 'credentials', '2026-12-01T10:09:03Z', '2026-12-01T10:09:03Z', '2026-12-01T10:09:06Z', '00000000-0000-4000-8000-000000000110', true),
  ('00000000-0000-4000-8000-000000000105', 'local-development', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000201', 'user', '00000000-0000-4000-8000-000000000014', 'When will the weekly summary arrive?', 'waiting', 'question', '2026-12-01T10:10:00Z', '2026-12-01T10:10:00Z', '2026-12-01T10:10:06Z', NULL, false),
  ('00000000-0000-4000-8000-000000000109', 'local-development', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000109', 'schedule', NULL, 'Check that every service answers.', 'succeeded', NULL, '2026-12-01T10:14:00Z', '2026-12-01T10:14:00Z', '2026-12-01T10:14:20Z', NULL, true)
ON CONFLICT (id) DO NOTHING;

INSERT INTO messages
  (id, owner_id, role, text, thread_id, turn_id, created_at, reaction, reaction_revision, answer_choices)
VALUES
  ('00000000-0000-4000-8000-000000000001', 'local-development', 'user', 'Please summarize the call notes.', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000101', '2026-12-01T10:00:00Z', NULL, 0, NULL),
  ('00000000-0000-4000-8000-000000000002', 'local-development', 'assistant', 'Here is a short summary: three open points and one decision.', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000101', '2026-12-01T10:00:05Z', '👍', 1, NULL),
  ('00000000-0000-4000-8000-000000000012', 'local-development', 'user', 'Send me a summary of the call notes every Monday.', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000102', '2026-12-01T10:05:00Z', NULL, 0, NULL),
  ('00000000-0000-4000-8000-000000000008', 'local-development', 'assistant', 'I will set up a weekly summary.', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000102', '2026-12-01T10:05:02Z', NULL, 0, NULL),
  ('00000000-0000-4000-8000-000000000003', 'local-development', 'assistant', 'I can create a weekly summary every Monday at 8:00.', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000103', '2026-12-01T10:05:05Z', NULL, 0, NULL),
  ('00000000-0000-4000-8000-000000000013', 'local-development', 'user', 'Put the call notes of this week into a digest and send it to me.', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000106', '2026-12-01T10:08:00Z', NULL, 0, NULL),
  ('00000000-0000-4000-8000-000000000007', 'local-development', 'assistant', 'I am putting the digest together.', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000106', '2026-12-01T10:08:05Z', NULL, 0, NULL),
  ('00000000-0000-4000-8000-000000000005', 'local-development', 'assistant', 'Still collecting the notes for the digest; step 1 of 2 is done.', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000107', '2026-12-01T10:08:20Z', NULL, 0, NULL),
  ('00000000-0000-4000-8000-000000000015', 'local-development', 'user', 'Pay the example.org order.', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000110', '2026-12-01T10:09:00Z', NULL, 0, NULL),
  ('00000000-0000-4000-8000-000000000009', 'local-development', 'assistant', 'I will pay the order.', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000110', '2026-12-01T10:09:02Z', NULL, 0, NULL),
  ('00000000-0000-4000-8000-000000000011', 'local-development', 'assistant', 'Please enter the security code of the payment.', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000111', '2026-12-01T10:09:05Z', NULL, 0, NULL),
  ('00000000-0000-4000-8000-000000000014', 'local-development', 'user', 'When will the weekly summary arrive?', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000105', '2026-12-01T10:10:00Z', NULL, 0, NULL),
  ('00000000-0000-4000-8000-000000000004', 'local-development', 'assistant', 'Should the summary arrive in the morning or in the evening?', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000105', '2026-12-01T10:10:05Z', NULL, 0,
   '{"options":
    [{"id": "00000000-0000-4000-8000-0000000000a1", "label": "In the morning"},
     {"id": "00000000-0000-4000-8000-0000000000a2", "label": "In the evening"}],
    "multiple": false}'::jsonb),
  ('00000000-0000-4000-8000-000000000006', 'local-development', 'assistant', 'Server check: every service answered.', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000109', '2026-12-01T10:14:10Z', NULL, 0, NULL)
ON CONFLICT (id) DO NOTHING;

INSERT INTO approvals
  (id, owner_id, thread_id, turn_id, action, args, status, created_at, source_message_id, confirmation_message_id, title)
VALUES
  ('00000000-0000-4000-8000-000000000501', 'local-development', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000103', 'NOD_schedule_create',
   '{"title": "Weekly summary", "prompt": "Summarize the call notes of the last week.",
     "kind": "recurring", "cron": "0 8 * * 1", "timeZone": "UTC"}'::jsonb, 'pending', '2026-12-01T10:05:05Z', '00000000-0000-4000-8000-000000000012', '00000000-0000-4000-8000-000000000003', 'Create a schedule')
ON CONFLICT (id) DO NOTHING;

INSERT INTO card_interactions
  (id, owner_id, thread_id, message_id, turn_id, session_id, options, multiple, status, created_at, updated_at)
VALUES
  ('00000000-0000-4000-8000-000000000401', 'local-development', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000004', '00000000-0000-4000-8000-000000000105', '00000000-0000-4000-8000-000000000201',
   '[{"id": "00000000-0000-4000-8000-0000000000a1", "label": "In the morning"},
     {"id": "00000000-0000-4000-8000-0000000000a2", "label": "In the evening"}]'::jsonb, false, 'open', '2026-12-01T10:10:05Z', '2026-12-01T10:10:05Z')
ON CONFLICT (id) DO NOTHING;

INSERT INTO tasks
  (id, owner_id, turn_id, session_id, source_message_id, message_id, title, done_when, brief, now_text, applied_revision, created_at, updated_at)
VALUES
  ('00000000-0000-4000-8000-000000000601', 'local-development', '00000000-0000-4000-8000-000000000107', '00000000-0000-4000-8000-000000000601', '00000000-0000-4000-8000-000000000013', '00000000-0000-4000-8000-000000000007', 'Digest of the call notes', 'The digest is sent', 'Put the call notes of this week into a digest.', 'Collecting the notes', 1, '2026-12-01T10:08:05Z', '2026-12-01T10:08:20Z'),
  ('00000000-0000-4000-8000-000000000602', 'local-development', '00000000-0000-4000-8000-000000000103', '00000000-0000-4000-8000-000000000602', '00000000-0000-4000-8000-000000000012', '00000000-0000-4000-8000-000000000008', 'Weekly summary', 'The schedule exists', 'Create a schedule for the summary.', 'Waiting for the approval', 1, '2026-12-01T10:05:02Z', '2026-12-01T10:05:06Z'),
  ('00000000-0000-4000-8000-000000000603', 'local-development', '00000000-0000-4000-8000-000000000111', '00000000-0000-4000-8000-000000000603', '00000000-0000-4000-8000-000000000015', '00000000-0000-4000-8000-000000000009', 'Order at example.org', 'The order is paid', 'Pay the order.', 'Waiting for the security code', 1, '2026-12-01T10:09:02Z', '2026-12-01T10:09:06Z')
ON CONFLICT (id) DO NOTHING;

UPDATE turns SET task_id = session_id WHERE source = 'task' AND id IN
  ('00000000-0000-4000-8000-000000000103', '00000000-0000-4000-8000-000000000107',
   '00000000-0000-4000-8000-000000000111');

INSERT INTO schedules
  (id, owner_id, title, prompt, cron, time_zone, created_at, next_run_at)
VALUES
  ('00000000-0000-4000-8000-000000000701', 'local-development',
   'Server check', 'Check that every service answers.', '0 * * * *', 'UTC',
   '2026-12-01T09:30:00Z', '2026-12-01T11:00:00Z')
ON CONFLICT (id) DO NOTHING;

INSERT INTO schedule_runs
  (id, owner_id, schedule_id, schedule_revision, job_id, title, turn_id,
   scheduled_for, time_zone, created_at)
VALUES
  ('00000000-0000-4000-8000-000000000702', 'local-development',
   '00000000-0000-4000-8000-000000000701', 0,
   '00000000-0000-4000-8000-000000000071', 'Server check',
   '00000000-0000-4000-8000-000000000109', '2026-12-01T10:14:00Z', 'UTC',
   '2026-12-01T10:14:00Z')
ON CONFLICT (id) DO NOTHING;

-- The schedule message 006 names the schedule through this event.
INSERT INTO turn_events (id, turn_id, type, summary, detail, created_at)
VALUES
  ('00000000-0000-4000-8000-0000000000e1', '00000000-0000-4000-8000-000000000109',
   'schedule_saved', 'Schedule saved', '00000000-0000-4000-8000-000000000701',
   '2026-12-01T10:14:15Z')
ON CONFLICT (id) DO NOTHING;

INSERT INTO vault_payments
  (id, owner_id, thread_id, turn_id, origin, amount_minor, currency, card_id, card_version, fields, document, destinations, status, created_at)
VALUES
  ('00000000-0000-4000-8000-000000000801', 'local-development', '00000000-0000-4000-8000-000000000201', '00000000-0000-4000-8000-000000000111', 'https://pay.example.org', 1200, 'USD', '00000000-0000-4000-8000-0000000000c1', repeat('0', 64), '{}'::jsonb, 'Payment for the example.org order', '{}'::jsonb, 'pending', '2026-12-01T10:09:04Z')
ON CONFLICT (id) DO NOTHING;

INSERT INTO chat_verification_questions
  (message_id, request_id)
VALUES
  ('00000000-0000-4000-8000-000000000011', '00000000-0000-4000-8000-000000000801')
ON CONFLICT (message_id) DO NOTHING;
