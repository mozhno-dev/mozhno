-- Enforce data-integrity invariants promised by the application layer.

-- 1. users.project_id must never be NULL (V53 backfilled but did not add the constraint).
DO $$
DECLARE
    fallback_project_id INTEGER;
BEGIN
    SELECT id INTO fallback_project_id FROM projects ORDER BY id LIMIT 1;
    IF fallback_project_id IS NULL THEN
        INSERT INTO projects (name) VALUES ('My Project') RETURNING id INTO fallback_project_id;
    END IF;
    UPDATE users SET project_id = fallback_project_id WHERE project_id IS NULL;
END $$;

ALTER TABLE users ALTER COLUMN project_id SET NOT NULL;

-- 2. Clean up legacy cross-project references WITHOUT broadening targeting:
-- disable any strategy that relied on data which is about to be removed.

-- Strategies pointing at a segment owned by another project.
UPDATE flag_strategies fs SET enabled = FALSE
FROM flags f
WHERE fs.flag_id = f.id
  AND EXISTS (
      SELECT 1 FROM strategy_segments ss
      JOIN segments s ON s.id = ss.segment_id
      WHERE ss.strategy_id = fs.id AND s.project_id <> f.project_id
  );

-- Strategies referencing a segment that contains a foreign context condition.
UPDATE flag_strategies fs SET enabled = FALSE
WHERE EXISTS (
    SELECT 1 FROM strategy_segments ss
    JOIN segments s ON s.id = ss.segment_id
    JOIN segment_contexts sc ON sc.segment_id = s.id
    JOIN context_definitions cd ON cd.id = sc.context_definition_id
    WHERE ss.strategy_id = fs.id AND cd.project_id <> s.project_id
);

-- Remove segments containing foreign context conditions (their consumers are disabled above).
DELETE FROM segments s
WHERE EXISTS (
    SELECT 1 FROM segment_contexts sc
    JOIN context_definitions cd ON cd.id = sc.context_definition_id
    WHERE sc.segment_id = s.id AND cd.project_id <> s.project_id
);

DELETE FROM strategy_segments ss
USING flag_strategies fs, flags f, segments s
WHERE ss.strategy_id = fs.id
  AND fs.flag_id = f.id
  AND ss.segment_id = s.id
  AND s.project_id <> f.project_id;

DELETE FROM segment_contexts sc
USING segments s, context_definitions cd
WHERE sc.segment_id = s.id
  AND sc.context_definition_id = cd.id
  AND cd.project_id <> s.project_id;

UPDATE flag_strategies fs
SET context_definition_id = NULL
FROM flags f, context_definitions cd
WHERE fs.flag_id = f.id
  AND fs.context_definition_id = cd.id
  AND cd.project_id <> f.project_id;

DELETE FROM flag_strategies fs
USING flags f, environments e
WHERE fs.flag_id = f.id
  AND fs.environment_id = e.id
  AND e.project_id <> f.project_id;

DELETE FROM flag_tag_values ftv
USING flags f, tags t
WHERE ftv.flag_id = f.id
  AND ftv.tag_id = t.id
  AND t.project_id <> f.project_id;

DELETE FROM api_keys k
USING environments e
WHERE k.environment_id = e.id
  AND e.project_id <> k.project_id;

-- 3. flag_strategies must reference an existing environment and context definition;
-- remove orphaned rows before adding FKs.
DELETE FROM flag_strategies s
WHERE NOT EXISTS (SELECT 1 FROM environments e WHERE e.id = s.environment_id);

DELETE FROM flag_strategies s
WHERE s.context_definition_id IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM context_definitions cd WHERE cd.id = s.context_definition_id);

DO $$ BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.table_constraints
        WHERE constraint_name = 'fk_flag_strategies_environment' AND table_name = 'flag_strategies'
    ) THEN
        ALTER TABLE flag_strategies
            ADD CONSTRAINT fk_flag_strategies_environment
            FOREIGN KEY (environment_id) REFERENCES environments(id) ON DELETE CASCADE;
    END IF;
END $$;

DO $$ BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.table_constraints
        WHERE constraint_name = 'fk_flag_strategies_context_definition' AND table_name = 'flag_strategies'
    ) THEN
        ALTER TABLE flag_strategies
            ADD CONSTRAINT fk_flag_strategies_context_definition
            FOREIGN KEY (context_definition_id) REFERENCES context_definitions(id) ON DELETE SET NULL;
    END IF;
END $$;
