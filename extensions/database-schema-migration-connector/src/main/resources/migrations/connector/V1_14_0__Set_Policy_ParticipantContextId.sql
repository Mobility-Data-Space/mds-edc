-- Before EDC 1.0.0 the "always-true" policy was created without a participant context. V1_5_0 sets it only on the rows
-- that exist when it runs, so on databases created afterwards the policy kept a NULL participant context: it cannot be
-- found by participant context, and creating it again at boot violates the primary key.
UPDATE edc_policydefinitions SET participant_context_id = '${ParticipantContextId}' WHERE participant_context_id IS NULL;
