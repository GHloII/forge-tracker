ALTER TABLE task_revisions ADD COLUMN undo_revision INTEGER;
ALTER TABLE task_revisions ADD COLUMN redo_revision INTEGER;

UPDATE task_revisions AS current
SET undo_revision = (
  SELECT max(previous.revision)
  FROM task_revisions AS previous
  WHERE previous.task_id = current.task_id AND previous.revision < current.revision
);
