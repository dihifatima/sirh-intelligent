package ma.sirh.backend.entity;

import jakarta.persistence.*;

@Entity @Table(name = "candidate_identity_sources", uniqueConstraints = @UniqueConstraint(columnNames = {"candidate_id", "field_name"}))
public class CandidateIdentitySource {
    public enum FieldName { FULL_NAME, EMAIL, PHONE, CITY }
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "candidate_id", nullable = false) public Candidate candidate;
    @Enumerated(EnumType.STRING) @Column(name = "field_name", nullable = false, length = 20) public FieldName fieldName;
    @Column(nullable = false) public String evidence;
    @Column(name = "source_page", nullable = false) public Integer sourcePage;
    @Column(name = "source_block", nullable = false) public Integer sourceBlock;
}
