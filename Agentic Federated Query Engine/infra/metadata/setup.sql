-- Learning walkthrough: PostgreSQL setup creates a separate metadata role and database. The query engine writes job state here while source readers remain scoped to data access.
-- Run only with the local PostgreSQL administrator from setup-metadata.ps1.
SELECT format('CREATE ROLE fqe_job_writer LOGIN PASSWORD %L', :'metadata_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'fqe_job_writer') \gexec
SELECT 'CREATE DATABASE fqe_metadata OWNER fqe_job_writer'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'fqe_metadata') \gexec
REVOKE CONNECT ON DATABASE fqe_metadata FROM PUBLIC;
GRANT CONNECT ON DATABASE fqe_metadata TO fqe_job_writer;
