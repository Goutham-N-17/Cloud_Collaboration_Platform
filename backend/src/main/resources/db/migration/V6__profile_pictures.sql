-- Names the object with the picture; every new picture gets a new key, so browsers may keep them.
ALTER TABLE user_profiles ADD COLUMN avatar_key UUID;
