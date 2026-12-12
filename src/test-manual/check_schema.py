#!/usr/bin/env python3
"""
Checks that the database tables match the Java entities in Models.java (column names, types, NOT NULL, unique rules).
Run it after you change an entity or add a Flyway migration:

    python3 backend/src/test-manual/check_schema.py "postgresql://user:pass@host:5432/dbname"

Needs the psql command. Prints OK or the list of differences. Only reads, changes nothing.
"""
import re, subprocess, sys, pathlib

MODELS = pathlib.Path(__file__).resolve().parents[1] / "main/java/com/school/model/Models.java"
src = MODELS.read_text()
snake = lambda n: re.sub(r"([A-Z])", lambda m: "_" + m.group(1).lower(), n)

def psql(sql):
    out = subprocess.run(["psql", sys.argv[1], "-At", "-F", "|", "-c", sql], capture_output=True, text=True)
    if out.returncode: sys.exit(out.stderr)
    return [l.split("|") for l in out.stdout.strip().splitlines() if l]

# ---- read the entities ----
expected, uniques = {}, {}
bases = {"Base": [("id", "bigint", True), ("created_at", "timestamp with time zone", False)]}
bases["Owned"] = bases["Base"] + [("school_id", "bigint", True)]
lines = src.splitlines()
entities = []   # (annotation line, parent class, body lines)
for n, line in enumerate(lines):
    if "@Entity" not in line: continue
    decl = re.match(r"\s*public static class (\w+) extends (\w+) \{", lines[n + 1])
    end = next(k for k in range(n + 2, len(lines)) if lines[k] == "    }")
    entities.append((line, decl.group(2), lines[n + 2:end]))
for ann, parent, body_lines in entities:
    body = "\n".join(body_lines)
    t = re.search(r'@Table\(name = "(\w+)"', ann)
    table = t.group(1)
    cols = list(bases[parent])
    for line in body.splitlines():
        f = re.match(r"\s*((?:@\w+(?:\([^)]*\))?\s*)*)public (\w+) (\w+)(?: = [^;]+)?;", line)
        if not f: continue
        fa, typ, fname = f.groups()
        length = re.search(r"length = (\d+)", fa); prec = re.search(r"precision = (\d+), scale = (\d+)", fa)
        if "columnDefinition = \"TEXT\"" in fa: sql = "text"
        elif typ == "String" or "@Enumerated" in fa: sql = f"character varying({length.group(1) if length else 255})"
        elif typ == "BigDecimal": sql = f"numeric({prec.group(1)},{prec.group(2)})" if prec else "numeric(38,2)"
        elif typ in ("Long",): sql = "bigint"
        elif typ in ("Integer", "int"): sql = "integer"
        elif typ in ("boolean", "Boolean"): sql = "boolean"
        elif typ == "Instant": sql = "timestamp with time zone"
        elif typ == "LocalDate": sql = "date"
        else: sys.exit(f"{table}.{fname}: unknown Java type {typ}, teach check_schema.py about it")
        notnull = typ in ("boolean", "int") or "nullable = false" in fa
        cols.append((snake(fname), sql, notnull))
        if "unique = true" in fa: uniques.setdefault(table, set()).add((snake(fname),))
    expected[table] = cols
    for u in re.finditer(r"columnNames = \{([^}]*)\}", ann):
        uniques.setdefault(table, set()).add(tuple(snake(c.strip().strip('"')) for c in u.group(1).split(",")))

# ---- read the database ----
actual = {}
for tbl, col, typ, nn in psql("""select table_name, column_name,
    case when data_type='character varying' then 'character varying('||character_maximum_length||')'
         when data_type='numeric' then 'numeric('||numeric_precision||','||numeric_scale||')' else data_type end,
    is_nullable='NO' from information_schema.columns where table_schema='public' and table_name <> 'flyway_schema_history'"""):
    actual.setdefault(tbl, {})[col] = (typ, nn == "t")
db_unique = {}
for tbl, cols in psql("""select t.relname, string_agg(a.attname, ',' order by k.ord) from pg_index i
    join pg_class t on t.oid=i.indrelid join lateral unnest(i.indkey) with ordinality k(attnum, ord) on true
    join pg_attribute a on a.attrelid=t.oid and a.attnum=k.attnum
    where i.indisunique and not i.indisprimary and t.relnamespace='public'::regnamespace group by t.relname, i.indexrelid"""):
    db_unique.setdefault(tbl, set()).add(tuple(cols.split(",")))

problems = []
for table, cols in expected.items():
    if table not in actual: problems.append(f"table {table} is missing"); continue
    for name, typ, nn in cols:
        got = actual[table].get(name)
        if not got: problems.append(f"{table}.{name} is missing"); continue
        if got[0] != typ: problems.append(f"{table}.{name}: database has {got[0]}, entity needs {typ}")
        if nn and not got[1] and name != "id": problems.append(f"{table}.{name}: entity is a primitive/not null, database allows NULL")
    for extra in set(actual[table]) - {c[0] for c in cols}:
        problems.append(f"{table}.{extra} exists in the database but not in the entity (harmless, but check)")
    for u in uniques.get(table, ()):
        if u not in db_unique.get(table, set()): problems.append(f"{table}: unique rule on {u} is missing")
for table in set(actual) - set(expected): problems.append(f"table {table} exists in the database but has no entity")
print("\n".join(problems) if problems else f"OK: {len(expected)} tables, {sum(len(c) for c in expected.values())} columns match the entities")
sys.exit(1 if problems else 0)
