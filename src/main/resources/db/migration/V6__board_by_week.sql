-- The weekly board is counted in the API from one week's closes, by the app's rules, with at most
-- 5 closes a game day (BoardRules). The view that summed every close of every week isn't used.
drop view weekly_leaderboard;

-- The board reads one week of closes at a time.
create index cases_closed_week on cases (closed_on) where status = 'CLOSED';

-- When the server stored a case as closed. The phone sets closed_at. The board orders a day's
-- closes and breaks ties by this instead.
alter table cases add column closed_stored_at timestamptz;
