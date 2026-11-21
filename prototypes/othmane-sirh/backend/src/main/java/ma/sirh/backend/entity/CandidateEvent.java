package ma.sirh.backend.entity;

import jakarta.persistence.*;

@Entity @Table(name = "candidate_events")
public class CandidateEvent {
    public enum Type { EDUCATION, INTERNSHIP, EXPERIENCE, PROJECT, CERTIFICATION }
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "candidate_id", nullable = false) public Candidate candidate;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 20) public Type type;
    @Column(nullable = false) public String title;
    public String organization;
    @Column(name = "start_date", length = 10) public String startDate;
    @Column(name = "end_date", length = 10) public String endDate;
    public String description;
    @Column(nullable = false) public String evidence;
    @Column(name = "source_page", nullable = false) public Integer sourcePage;
    @Column(name = "source_block", nullable = false) public Integer sourceBlock;
}
