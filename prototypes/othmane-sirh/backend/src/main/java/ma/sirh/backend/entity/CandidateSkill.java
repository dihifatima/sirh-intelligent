package ma.sirh.backend.entity;

import jakarta.persistence.*;

@Entity @Table(name = "candidate_skills")
public class CandidateSkill {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "candidate_id", nullable = false) public Candidate candidate;
    @Column(nullable = false) public String name;
    @Column(nullable = false) public String evidence;
    @Column(name = "source_page", nullable = false) public Integer sourcePage;
    @Column(name = "source_block", nullable = false) public Integer sourceBlock;
}
