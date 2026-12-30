-- Installed after Hibernate and chat.sql, in one transaction. Never reseed on restart.
CREATE TABLE IF NOT EXISTS response_revisions (
    scope text PRIMARY KEY,
    revision bigint NOT NULL DEFAULT 0
);
ALTER TABLE response_revisions ENABLE ROW LEVEL SECURITY;
INSERT INTO response_revisions(scope) VALUES ('posts'), ('people')
ON CONFLICT DO NOTHING;

CREATE OR REPLACE FUNCTION bump_response_revision() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    UPDATE response_revisions SET revision = revision + 1 WHERE scope = TG_ARGV[0];
    RETURN NULL;
END;
$$;

-- Feed, search and profile pages share the same assembled post representation.
DO $$
DECLARE relation text;
BEGIN
    FOREACH relation IN ARRAY ARRAY['posts','post_tags','post_images','post_likes',
            'post_technologies','technologies','user_technologies'] LOOP
        EXECUTE format('CREATE OR REPLACE TRIGGER revise_posts AFTER INSERT OR UPDATE OR DELETE
            ON %I FOR EACH ROW EXECUTE FUNCTION bump_response_revision(''posts'')', relation);
    END LOOP;
END;
$$;

CREATE OR REPLACE TRIGGER revise_people AFTER UPDATE OR DELETE ON users
FOR EACH ROW EXECUTE FUNCTION bump_response_revision('people');

-- Mark both sides of a moved row. Lock participants in a stable order for concurrent sends.
CREATE OR REPLACE FUNCTION revise_related_responses() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    affected text[];
BEGIN
    CASE TG_TABLE_NAME
        WHEN 'comments' THEN affected := ARRAY[OLD.post_id, NEW.post_id];
        WHEN 'posts' THEN affected := ARRAY[OLD.id, NEW.id];
        WHEN 'dm_messages' THEN
            affected := ARRAY[OLD.sender_id, OLD.recipient_id, NEW.sender_id, NEW.recipient_id];
        WHEN 'dm_threads' THEN
            IF TG_OP = 'UPDATE' AND OLD IS NOT DISTINCT FROM NEW THEN RETURN NULL; END IF;
            affected := ARRAY[OLD.low_id, OLD.high_id, NEW.low_id, NEW.high_id];
    END CASE;

    INSERT INTO response_revisions(scope, revision)
    SELECT DISTINCT TG_ARGV[0] || owner_id, 1
    FROM unnest(affected) AS owners(owner_id)
    WHERE owner_id IS NOT NULL ORDER BY 1
    ON CONFLICT (scope) DO UPDATE SET revision = response_revisions.revision + 1;
    RETURN NULL;
END;
$$;

CREATE OR REPLACE TRIGGER revise_comments AFTER INSERT OR UPDATE OR DELETE ON comments
FOR EACH ROW EXECUTE FUNCTION revise_related_responses('comments:');
CREATE OR REPLACE TRIGGER revise_comment_count AFTER UPDATE OF comments_count ON posts
FOR EACH ROW WHEN (OLD.comments_count IS DISTINCT FROM NEW.comments_count)
EXECUTE FUNCTION revise_related_responses('comments:');

CREATE OR REPLACE TRIGGER revise_messages AFTER INSERT OR UPDATE OR DELETE ON dm_messages
FOR EACH ROW EXECUTE FUNCTION revise_related_responses('chat:');
CREATE OR REPLACE TRIGGER revise_threads AFTER INSERT OR UPDATE OR DELETE ON dm_threads
FOR EACH ROW EXECUTE FUNCTION revise_related_responses('chat:');
