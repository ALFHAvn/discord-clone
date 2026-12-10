ALTER TABLE server_members
    ADD COLUMN role VARCHAR(16) NOT NULL DEFAULT 'MEMBER',
    ADD CONSTRAINT server_members_role_check CHECK (role IN ('MEMBER', 'MODERATOR'));
