-- Nome de exibição do usuário (para quem não tem cadastro de funcionário). Nunca é o e-mail.
alter table app_user add column display_name varchar(120);
alter table app_user add constraint ck_app_user_display_name
    check (display_name is null or (length(btrim(display_name)) >= 2 and position('@' in display_name) = 0));
