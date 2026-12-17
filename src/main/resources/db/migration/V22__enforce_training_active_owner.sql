CREATE UNIQUE INDEX training_execution_active_owner_uq ON training_execution(owner_user_id)
    WHERE status IN ('PENDING', 'RUNNING', 'CANCEL_REQUESTED');

DROP INDEX training_execution_active_owner_idx;
