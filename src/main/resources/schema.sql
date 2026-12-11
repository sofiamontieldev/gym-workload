create table if not exists workload_lock (
    id integer primary key,
    snapshot_loaded boolean not null default false,
    snapshot_cutoff bigint not null default -1,
    snapshot_id char(36),
    latest_sequence bigint not null default 0
);



create table if not exists workload_trainer (
    username varchar(255) primary key,
    first_name varchar(255) not null,
    last_name varchar(255) not null,
    active boolean not null,
    revision bigint not null
);

create table if not exists workload_training (
    training_id bigint primary key,
    trainer_username varchar(255) not null,
    training_date date not null,
    minutes integer not null check (minutes > 0),
    cancelled boolean not null,
    foreign key (trainer_username) references workload_trainer(username)
);

create table if not exists workload_month (
    trainer_username varchar(255) not null,
    month_start date not null,
    minutes bigint not null check (minutes >= 0),
    primary key (trainer_username, month_start),
    foreign key (trainer_username) references workload_trainer(username)
);

create table if not exists workload_change (
    operation_id char(36) primary key,
    training_id bigint not null,
    payload_hash char(64) not null,
    foreign key (training_id) references workload_training(training_id)
);

create table if not exists workload_profile_operation (
    operation_id char(36) primary key,
    payload_hash char(64) not null
);
