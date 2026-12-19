-- Align legacy default context definitions with the SDK context key convention ("userId").
-- Only rename the auto-created definition when there is no conflicting "userId" entry.
UPDATE context_definitions cd
SET context_key = 'userId'
WHERE cd.context_key = 'user_id'
  AND cd.name = 'userId'
  AND NOT EXISTS (
      SELECT 1 FROM context_definitions other
      WHERE other.project_id = cd.project_id AND other.context_key = 'userId'
  );
