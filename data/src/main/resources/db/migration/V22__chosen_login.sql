ALTER TABLE accounts ADD COLUMN login_chosen boolean NOT NULL DEFAULT false;
UPDATE accounts SET login_chosen=true WHERE password_hash IS NOT NULL OR
    login !~ '^(triceratops|stegosaurus|diplodocus|velociraptor|allosaurus|ankylosaurus|brachiosaurus|tyrannosaurus)_[0-9]+$';
