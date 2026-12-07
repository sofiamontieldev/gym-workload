create table workload_lock (
    id integer primary key,
    snapshot_loaded boolean not null default false
);

insert into workload_lock (id) values (1);

create table workload_trainer (
    username varchar(255) primary key,
    first_name varchar(255) not null,
    last_name varchar(255) not null,
    active boolean not null,
    revision bigint not null
);

create table workload_training (
    training_id bigint primary key,
    trainer_username varchar(255) not null references workload_trainer(username),
    training_date date not null,
    minutes integer not null check (minutes > 0),
    cancelled boolean not null
);

create table workload_month (
    trainer_username varchar(255) not null references workload_trainer(username),
    month_start date not null,
    minutes bigint not null check (minutes >= 0),
    primary key (trainer_username, month_start)
);

create table workload_change (
    operation_id uuid primary key,
    training_id bigint not null references workload_training(training_id),
    payload_hash char(64) not null
);
