-- Migrate existing hubs without assigning historical messages to a guessed token.
-- The schema upgrade runs once, inside the same SQLite transaction as the backfill.
DROP TRIGGER IF EXISTS message_added;
DROP TRIGGER IF EXISTS message_removed;
DROP TRIGGER IF EXISTS message_edited;
DROP TABLE IF EXISTS message_usage;
ALTER TABLE messages ADD COLUMN owner TEXT NOT NULL DEFAULT 'legacy';
ALTER TABLE state ADD COLUMN owner TEXT NOT NULL DEFAULT 'legacy';
CREATE TABLE usage (
    owner TEXT PRIMARY KEY,
    messages INTEGER NOT NULL DEFAULT 0,
    files INTEGER NOT NULL DEFAULT 0,
    scheduled INTEGER NOT NULL DEFAULT 0,
    metadata INTEGER NOT NULL DEFAULT 0
);

-- Both the owner and global counters include the pending rows. Delivery moves
-- the row out of scheduled usage without charging the payload a second time.
CREATE VIEW sizes AS SELECT owner, id, coalesce(octet_length(body),0) AS bytes,
    coalesce(length(upload),0) AS files, sent FROM messages;
INSERT INTO usage(owner, messages, files, scheduled)
    SELECT owner, sum(bytes), sum(files), sum(iif(sent=0,bytes+files,0)) FROM sizes GROUP BY owner;
INSERT INTO usage(owner, metadata)
    SELECT owner, sum(octet_length(key)+octet_length(value)) FROM state GROUP BY owner
    ON CONFLICT(owner) DO UPDATE SET metadata=excluded.metadata;

CREATE TRIGGER message_added AFTER INSERT ON messages BEGIN
    INSERT INTO usage(owner,messages,files,scheduled)
    SELECT owner,bytes,files,iif(sent=0,bytes+files,0) FROM sizes WHERE id=new.id
    ON CONFLICT(owner) DO UPDATE SET messages=messages+excluded.messages,
        files=files+excluded.files, scheduled=scheduled+excluded.scheduled;
END;
CREATE TRIGGER message_removed BEFORE DELETE ON messages BEGIN
    UPDATE usage SET
        messages=messages-coalesce(octet_length(old.body),0),
        files=files-coalesce(length(old.upload),0),
        scheduled=scheduled-iif(old.sent=0,coalesce(octet_length(old.body),0)+coalesce(length(old.upload),0),0)
    WHERE owner=old.owner;
END;
CREATE TRIGGER message_sent AFTER UPDATE OF sent ON messages WHEN old.sent<>new.sent BEGIN
    UPDATE usage SET scheduled=scheduled+(old.sent-new.sent)*
        (coalesce(octet_length(old.body),0)+coalesce(length(old.upload),0))
    WHERE owner=old.owner;
END;
CREATE TRIGGER state_added AFTER INSERT ON state BEGIN
    INSERT INTO usage(owner,metadata) VALUES(new.owner,octet_length(new.key)+octet_length(new.value))
    ON CONFLICT(owner) DO UPDATE SET metadata=metadata+excluded.metadata;
END;
CREATE TRIGGER state_removed AFTER DELETE ON state BEGIN
    UPDATE usage SET metadata=metadata-octet_length(old.key)-octet_length(old.value)
    WHERE owner=old.owner;
END;
