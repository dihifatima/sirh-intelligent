package ma.sirh.backend.entity;

import jakarta.persistence.*;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity @Table(name = "candidates")
public class Candidate {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
    @Column(name = "job_id", unique = true) public UUID jobId;
    @Column(name = "pdf_sha256", length = 64) public String pdfSha256;
    @Column(name = "full_name") public String fullName;
    public String email;
    public String phone;
    public String city;
    @Column(name = "created_at", nullable = false, insertable = false, updatable = false) public OffsetDateTime createdAt;
    @OneToMany(mappedBy = "candidate", cascade = CascadeType.ALL, orphanRemoval = true) public List<CandidateEvent> events = new ArrayList<>();
    @OneToMany(mappedBy = "candidate", cascade = CascadeType.ALL, orphanRemoval = true) public List<CandidateSkill> skills = new ArrayList<>();
    @OneToMany(mappedBy = "candidate", cascade = CascadeType.ALL, orphanRemoval = true) public List<CandidateIdentitySource> identitySources = new ArrayList<>();
}
