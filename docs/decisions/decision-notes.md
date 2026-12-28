# Decision Notes: Payments Simulator

The decisions behind this project: what I needed to solve, what I considered, what I picked, what it costs me, and how I proved it.

**Milestone 1 entries (1 to 6, 8 and 9) are final as of 27 Dec 2026.** Decision 7 is a rough note, and 10 comes later in milestone 2.

| # | Decision | Status |
|---|---|---|
| 1 | Ledger design (headline) | Final |
| 2 | How money is stored | Final |
| 3 | Audit trail | Final |
| 4 | Where rules are enforced | Final |
| 5 | Holds outside the ledger | Final |
| 6 | Concurrency control for balance checks (headline) | Final |
| 7 | Architecture: one app and my own message bus | Rough note, proof to come |
| 8 | Idempotency (headline) | Ledger half final; request keys in milestone 2 |
| 9 | Authorisation status as a state machine | Final |
| 10 | Timeouts, retries and reversals | Milestone 2 |

---

## 1. Ledger design (headline)

**Problem**
I need balances that are always correct and that I can explain.

**Options**
1. A balance column on each account
2. A balance column plus a transaction log
3. A double entry ledger, with balances calculated from postings

**Choice: double entry**
Every entry's lines sum to zero, so money can't be created or lost, and the database enforces that. Balances are calculated from the postings, so they can't drift away from the history, and I can work out what a balance was at any point in the past.

**Trade off**
More rows and more complex writes, and adding up postings gets slower as history grows. If that ever became a problem, I'd keep a cached balance on the account and check it against the sum.

**Proof**
- 18 schema tests against real Postgres cover balanced, single posting, empty and unbalanced entries.
- Sam deposits 200 and spends 50. His postings sum to minus 150, and he sees 150.

---

## 2. How money is stored

**Problem**
Money has to be exact. Fractions of a cent should never appear or disappear because something rounded them quietly.

**Options**
1. NUMERIC(19,2)
2. NUMERIC(19,4) with a check that every amount is whole cents
3. BIGINT cents

**Choice: NUMERIC(19,2)**
AUD has 2 decimal places, and this saves converting by 100 everywhere. The catch is that Postgres silently rounds extra decimals when you insert them, so Java rejects any amount with more than 2 decimal places before it gets there.

**Trade off**
The database can't catch extra decimals by itself, so this relies on every write going through my Java checks.

**Proof**
- One test shows Postgres turning 50.005 into 50.01 without complaining.
- Others show Java rejecting 10.499 for a posting and 200.001 for a deposit, with nothing saved.

---

## 3. Audit trail

**Problem**
The money history has to work as evidence. It needs to be complete, explain what happened, when and why, and be impossible to change quietly.

**Options**
1. Allow edits and keep no history
2. Allow edits and copy old values into a history table
3. Append only tables, where corrections are reversing entries

**Choice: append only**
Database triggers block any change or delete on ledger entries and postings. The ledger is the history, so the two can never disagree, and a correction shows up as a visible reversing entry. Every entry records when it happened and why.

**The gap I found and closed**
Blocking edits wasn't enough, because a later transaction could still add a balanced pair of lines to an old entry. Say capture 7 charged Sam 50 on Monday. On Thursday, someone adds +10 for Sam and minus 10 for payable to the same entry. It still sums to zero, but now it says Sam was charged 60, with no reason, and it looks like it all happened on Monday.

I could rely on my own code never doing this, give postings a date and look for late ones, or block it. I chose a trigger that only accepts a posting if its entry was created in the same transaction. An entry is like a signed receipt: committing is the signature, and new money needs a new entry. The date would only have found the damage afterwards.

**Trade off**
There are no quick fixes, because a correction needs a reversing entry plus the right one. The data grows forever, nothing records who made a change, and a database superuser could still turn the triggers off. The triggers are also invisible to someone reading only the Java.

**Proof**
- Schema tests show updates, deletes and truncation are rejected.
- After a deposit of 200 commits, a manual SQL insert on the same entry is refused with "already committed", and Sam still has 200.

---

## 4. Where rules are enforced

**Problem**
The money rules (balanced entries, one bank's books per entry, matching currency, append only, whole cents) have to hold no matter what writes the data.

**Options**
1. Database only, with constraints and triggers
2. Java only
3. Both

**Choice: both**
The database is the last line of defence. It still holds if data comes in through manual SQL, a future module, or a bug. Java checks first, so errors show up earlier and are easier to read. Two rules can only live in Java: rejecting extra decimals, and checking what a customer can spend.

**Insufficient funds**
The real decline happens in the issuer when Sam taps, against his available balance. It's saved as a declined authorisation and commits normally. The ledger has its own check too, as a safety net. If that one ever fires, something upstream is broken, so everything rolls back.

**Trade off**
Rules are written twice and can drift apart, and changing one needs a migration. The rules also can't tell if money went to the wrong account. My first capture credited cash when it should have credited payable to network. The entry still summed to zero, so the database accepted it. Only a test that checks each account catches that.

**Proof**
- 18 schema tests insert bad data with raw SQL, skipping Java completely, and the database rejects every one.
- 4 unit tests show Java rejecting the same kinds of mistakes without a database.

---

## 5. Holds outside the ledger

**Problem**
When Sam taps his card, the issuer approves the payment and reserves the money, but nothing has moved yet. What he can spend has to drop straight away, while his posted balance stays the same until the merchant captures.

**Options**
1. Holds as pending entries in the ledger
2. One held amount column on the account
3. One row per authorisation, where an approved authorisation is the hold

**Choice: one row per authorisation**
The ledger only records money that has really moved. If holds lived there, a hold of 500 that expired would need a second entry to undo it, so two entries for money that never moved. A single held amount column can't tell holds apart, so I couldn't release or capture one by itself. With a row each, a hold of 60 can be captured for 35 and the other 25 frees up.

**When a hold expires**
If a hotel holds 500 and forgets about it, that money can't stay blocked forever, so every hold has a deadline (7 days by default). Every money query checks the deadline when it reads, so the money frees up the moment it passes and nothing has to run. With only a nightly job, a hold that expired just after midnight would block Sam for almost another day, or forever if the job broke.

The rule lives in one place, a view called issuer_active_hold: approved, and not past its deadline. A view is a saved query, so it's always current.

**Trade off**
Available balance is now posted minus active holds, so it comes from two tables and the ledger's triggers can't protect it. That rule lives only in my issuer code, and it's the reason I need SERIALIZABLE (decision 6). The view also only protects queries that use it, so the tests are the safety net. Taps on an unknown card aren't saved, so there's no record of them.

**Proof**
- Two taps of 150 against 200 available, 100 times: exactly one approved every time, and 99 runs needed a retry.
- Holds of 100 and 50 count against a balance of 300, while a released hold and an expired one don't. A tap of 160 is declined and 150 is approved.
- Full capture of 50 from 200: posted drops to 150, held drops to 0, and what Sam can spend stays at 150 before and after.
- Partial capture of 35 on a hold of 60: Sam ends at 165 with nothing held.

---

## 6. Concurrency control for balance checks (headline)

**Problem**
Two payments hit the same account at the same moment. Both read the old balance, both pass the check, and the account overspends. Two payments of 150 against 200 leave minus 100.

**Options**
1. Row lock with SELECT FOR UPDATE. The second payment waits for the first.
2. Optimistic locking with a version column. A mismatch when writing means retry.
3. SERIALIZABLE isolation. Postgres cancels one of the clashing transactions and my code retries it.

**Choice: SERIALIZABLE**
Available balance is a total across two tables, so there's no single row whose lock naturally covers it. With row locks, every path has to remember to lock the same row first, and one forgotten lock silently brings the bug back. SERIALIZABLE catches the clash whether anyone remembered or not.

**How it works**
My code and Postgres have separate jobs. My code knows the rule: read the balance, and decline if the amount doesn't fit. Postgres has no idea that rule exists. It records what each transaction read, and if two transactions each write into what the other one read, it cancels one. The retry reads the new balance, and my code makes the real decision.

So a cancellation never means "too much money". It means "what you read has changed, check again". Two taps of 10 can clash too, even though both fit.

**Totals need it, single rows don't**
If a rule is about one row (is this hold still approved?), both requests fight over that row and a conditional update is enough (decision 9). If it's about a total across many rows, each request adds its own new row and there's nothing shared to fight over. That's where I need SERIALIZABLE.

Capture and release would be safe without it. I still run them in SERIALIZABLE, because capture posts to the ledger, where the balance check requires it, and one rule for every money path is easier to get right than deciding method by method.

**Retry design**
- **Around the transaction:** after a cancellation Postgres treats the transaction as dead, so every attempt needs a fresh one.
- **Only clashes are retried** (SQL states 40001 and 40P01). A decline or a bug is never retried.
- **Up to 5 attempts,** waiting 10, 20, 40 and 80 ms plus a little randomness, so two payments don't keep colliding. The worst case is about 200 ms.
- **The balance is read inside the transaction.** Postgres can't notice a clash on something it never saw me read.
- **Forgetting it fails loudly.** Balance checks ask Postgres for the isolation level and refuse to run at anything weaker.
- **If all 5 fail,** authorise answers DECLINED with SYSTEM_ERROR. Nothing was saved, so it's safe to try again.

**Trade off**
Every money path needs retry logic, and busy accounts will see more cancellations. Postgres is cautious, so it sometimes cancels payments that didn't really clash, most likely because it tracks reads by page. If that ever cost too much, I'd lock the account row as the single way into every money path.

**Why I knew this**
In MARS, two requests inserted the same row at once. One failed, the failed state stayed in the session, and the retry crashed on it. That taught me a retry needs its own fresh transaction.

**Proof**
- Ledger race, forced to collide: 100 of 100 correct, each with exactly 1 retry.
- The same ledger race without SERIALIZABLE: overspent in 20 of 20 runs.
- Issuer race across both tables: 100 of 100 correct, 99 needed a retry.
- The cost: two different accounts still clashed in 100 of 100 runs on my small test database, though both payments went through every time.
- Reading the balance outside the transaction (a separate script): nothing cancelled and 300 held against 200, in 50 of 50 runs.

---

## 7. Architecture: one app and my own message bus
Rough note from 28 Dec. Polish it at the end of milestone 2.

**Problem**
Real banks are separate companies, so a message between them can get lost, arrive late or arrive twice. If EASTPAC calls the issuer's authorise method directly, an answer always comes back. The problem is hidden, and I'd have nothing to test timeouts and retries against.

**Options**
1. One app, with direct method calls between the parties
2. One app, with a small message bus I build
3. Four separate apps, with Kafka or RabbitMQ carrying the messages

**Choice: one app with my own bus**
This is a simulation, so I need to cause failures on purpose and see them happen. My bus can lose, delay or repeat a chosen message, and it does the same thing every time I run the test. Every message passes through one place, so the visualiser can show each step. If I never wanted to simulate failures, direct calls would be simpler and better.

Four apps would be more realistic, but that's weeks of setup that has nothing to do with payments. Kafka and RabbitMQ are built to avoid losing messages, and I want to lose them. Spring's own events have no built in reply or timeout, and a tap needs both.

Each party still commits its own transactions, like real banks do. So NAP can save a hold even when its reply never arrives.

**Trade off**
- One line of code becomes a request, a route, a reply and a wait. Every message has to reach the right party, and many payments run at once.
- Bugs are harder to follow, because a payment is spread over several messages. Each message needs a shared payment ID so I can trace it.
- Messages only live in memory, so a crash loses any that are on their way.
- All parties share one app, so nothing physically stops one from calling another directly and skipping the bus.
- It can't grow past one app. That's fine for a simulator, and real banks would need a proper messaging system.

**Proof (to come)**
Lose NAP's first reply on purpose. NAP has the hold saved, and EASTPAC times out.

---

## 8. Idempotency (headline)
The ledger half is built. Request keys come in milestone 2. My early idea: save the key first, in the same transaction as the work, along with the answer. A repeat gets the stored answer, and the same key with a different request is refused.

**Problem**
The same capture must never be posted twice, because a second entry would move the money twice. Duplicates come from retries, repeated messages, or two requests arriving at once.

**Options**
1. Check in Java, then insert. Two requests can both check, both find nothing, and both insert.
2. A unique constraint, and catch the error. The error kills the whole transaction, the same bug I hit in MARS.
3. A unique constraint with ON CONFLICT DO NOTHING. No error, and if nothing was inserted I return the existing entry.

**Choice: option 3**
Every entry records what caused it, like (CAPTURE, 7), and each cause can only be posted once. The constraint catches a duplicate whatever code wrote it, and the transaction stays usable. I insert the entry before checking the balance, so a repeat of something already posted still succeeds even if the balance has dropped since.

**Trade off**
It only protects ledger entries. A repeated tap could still create a second hold until request keys exist in milestone 2. A duplicate also returns the old entry without checking the amounts match, and one hold can only be captured once.

**Proof**
- Same cause posted twice in a row: one entry, same ID, and the balance isn't doubled.
- Same cause posted by two threads at once, 100 times: one entry every time, and both callers got the same ID.

---

## 9. Authorisation status as a state machine

**Problem**
After a payment is approved, more messages arrive: a capture, a release, a repeat of either, or one that turns up late. If any message can set any status, a late one can undo something money already depends on, like charging Sam for an order he cancelled.

**The rule**
A row is born APPROVED or DECLINED. Only APPROVED can move, to CAPTURED, RELEASED or EXPIRED, and those are final.

**Options for enforcing it**
1. A Java check: read the status, then update if the move is allowed
2. A trigger that throws on any illegal change
3. A conditional update that only changes the row if it's still active

**Choice: the conditional update**
The check and the change happen in one statement. An illegal move matches 0 rows, with no error, so the transaction stays healthy and I can answer with a clear reason. Late and repeated messages are normal in payments, so they should get an ordinary answer. A trigger would refuse them too, but by throwing, which rolls back everything, including the stored answer I'll need for request keys in milestone 2.

The reason I send back matters. ALREADY_RELEASED means no money moved. ALREADY_CAPTURED means it did, so a merchant should never treat that as a failed payment.

**Partial capture**
The status says where the hold is in its life, and captured_amount says how much. A capture of 35 on a hold of 60 is CAPTURED with 35. A capture bigger than the hold matches 0 rows too, and a database check backs that up.

**Trade off**
If someone writes an update without the condition, only my tests catch it. A hold can also only be captured once, so an order shipped in two parts would need a second authorisation.

**Proof**
- Same capture sent twice: SUCCESS, then ALREADY_CAPTURED, and Sam pays 50 once.
- Capture on a released, expired, declined or unknown authorisation: refused with the right reason, and no balance moves.
- A capture of 60 on a hold of 50 is refused, and capturing 50 afterwards still works.
- Capture against release at the same moment, seven sets of 100 runs: exactly one won every time, and the balance matched the winner. Capture won 421 of the 700 (about 60%, between 53 and 67 per set). I haven't worked out why it wins more often, and it doesn't affect correctness.

---

## Open questions
- **Correcting a wrong capture:** it can be reversed, but the right one can't reuse the same cause, because each cause is posted once. Either one adjustment entry for the difference, or a reversal plus a correction cause. Not needed for the January core.
- **Same cause, different amount:** a duplicate returns the old entry without comparing them, so a bug there would go unnoticed.
- **Retries running out in capture, release and deposit:** they still throw, which is safe because nothing was saved. In milestone 2 the message handler should answer "try again". It must never look like a final refusal, or the merchant would give up on money it's owed. Settle this with decision 10.
- **Why different accounts clash** (optional): tracking by page is the likely cause. To confirm it, look at SIRead locks in pg_locks, or put lots of accounts between the two and run the test again.
- **Reconciliation** (week of 11 Jan): check that temporary accounts return to zero, both banks agree, and every cause exists. Report problems and never fix money automatically.
- **Refunds:** refunds can't add up to more than was captured. That's a total across rows, so it needs SERIALIZABLE, unless I redesign it so one row holds the answer.

---

## Defaults (not logged)
Java 25, Maven, YAML config, Postgres 18 in Docker Compose, Flyway migrations, Testcontainers (real Postgres in tests, because the rules live in Postgres), runs locally, AUD only, ledger_ and issuer_ table prefixes, lookup tables for fixed lists, fictional bank names, environment variables for local credentials, JdbcClient for SQL.

- Each bank's own accounts (CASH, PAYABLE_TO_NETWORK) are created by a migration, and code finds them by bank and code.
- Foreign keys point from issuer tables to ledger tables, the same direction the code calls in. The ledger knows nothing about the issuer, which is also why an entry's cause has no foreign key.
- All banks share the same ledger tables, and every entry belongs to exactly one bank's books. So one card payment makes separate entries in each bank, joined up through the network and settlement.
- Card numbers are fake and stored as plain text. In production this would be a token, and only the last four digits would be visible.
- There's one issuer for now (NAP). With a second, the bank should be worked out from the account.
- For the README: anyone cloning the repo has to set the database username and password as environment variables. For Docker images, use eclipse temurin 25.