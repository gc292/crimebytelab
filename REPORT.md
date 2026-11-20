# CXX TechArena Esports / NewBurger / CrimeByteLab Project Report

*(DELETE ALL INSTRUCTION LINES, like this one, AFTER COMPLETING THEM.)*

*(Update this page as you progress in the project.)*

## 1. Design

### 1.1. Business Model
![Business Model Diagram](resources/SIRS_Business_Model_Diagram.drawio.png)

[XML file](resources/SIRS_Business_Model_Diagram.drawio.xml)

### 1.2. Security Policy

- Goal: Confidentiality, Availability and Authentication.
	- Policy: Evidence is accessible only to authorized personnel, whenever it is needed.

- Goal: Integrity
	- Policy: Evidence is protected from unauthorized changes, and any tampering can be detected.

- Goal: Containment
	- Policy: Evidence is handled only in trusted, dedicated environments.

- Goal: Accountability
	- Policy: Actions are recorded, and records are protected from alteration.

- Goal: Authenticity
	- Policy: Communications with customers are verified.

- Goal: Least privilege
	- Policy: Users get only the access their role requires.

- Goal: Isolation
	- Policy: Data moves in and out of the forensic environment only through controlled channels.


...

*(Size: 1/2 page.)*

### 1.3. System Architecture

*(System diagram of servers, networks, and the security mechanisms.)*

*(Diagram should be included both in `.png` format, with adequate width, and also `.drawio` source XML format.)*

...

*(Size: up to 1 page.)*

### 1.4. Security Mechanisms

**Confidentiality**
- Mechanism: Encrypted channels. Purpose: Data in transit can't be read or modified, and both endpoints are authenticated.
- Mechanism: Encrypted evidence and case files in storage, with one key per case. Purpose: Only actors cleared for a case, on a need-to-know basis, can read its files, and a breach of one case's key exposes no other case.
- Mechanism: Key management (keys stored separately from the data, access-controlled, rotated). Purpose: Storage encryption stays effective even if the storage itself is compromised.
- Mechanism: User authentication and RBAC with per-case assignment, least privilege and separation of duties. Purpose: Identify each person accessing the system and grant only the permissions their duties require, so administrators can't read evidence and examiners reach only assigned cases.

**Isolation**
- Mechanism: Network segmentation into forensic, corporate, DMZ and external zones. Purpose: Limit what a compromise in one zone can reach and keep evidence in the most protected zone.
- Mechanism: Default-deny filtering between zones. Purpose: Only explicitly allowed flows cross zone boundaries.
- Mechanism: Controlled transfer path between the corporate and forensic networks (and from external parties). Purpose: Be the only route into or out of the forensic zone, so all data crossing is monitored, logged and checked to detect exfiltration or injection.
- Mechanism: Malware inspection at the transfer path. Purpose: Stop malicious files entering the forensic zone from outside before they reach examiner systems.

**Integrity**
- Mechanism: Cryptographic hashes of evidence files, computed at acquisition and verified on every access and transfer. Purpose: Detect any modification of evidence.
- Mechanism: Write-once/read-only storage for original evidence. Purpose: Preserve originals so only copies are analyzed.

**Authenticity**
- Mechanism: Certificates issued per entity and server. Purpose: Bind each entity (UNIC, PGJ, TJN, examiners, servers) to a public key vouched for by a trusted authority, so identities and signatures can be verified without pre-shared secrets and compromised identities can be revoked.
- Mechanism: Mutual authentication for every request or transfer. Purpose: Both sides prove their identity before data is requested, sent or accepted, so evidence and reports reach only legitimate parties and forged requests are rejected.
- Mechanism: Digital signatures on requests from external entities (UNIC, PGJ), on case reports (examiners) and on reports sent to the TJN. Purpose: The receiver can verify the origin and unchanged content of every request and report.
- Mechanism: Replay protection (nonces/timestamps). Purpose: Stop an attacker who captured a valid request or report message from resending it.

**Accountability**
- Mechanism: Unique individual identities, no shared accounts. Purpose: Every action traces to one person.
- Mechanism: Tamper-evident audit logs (user, action, item, time, origin), stored where the logged user can't alter them. Purpose: Determine and prove who accessed what and in which context, and detect log manipulation.
- Mechanism: Chain-of-custody records. Purpose: Document every handover of an evidence item.
- Mechanism: Signed approvals and actions (case assignment, report release, evidence transfers). Purpose: Non-repudiation, so a responsible person can't later deny the action.

**Containment**
- Mechanism: Isolated analysis environment. Purpose: Malware in evidence can't compromise CrimeByteLab's infrastructure or exfiltrate data.
- Mechanism: Reimaging workstations after each analysis. Purpose: Undetected malware can't persist across examinations, within or between cases.

Certificates bind each entity and server to a verifiable public key; mutual authentication uses those certificates to prove identities before any exchange; and encrypted channels then carry the authenticated exchange, so that data is only sent to, and accepted from, verified parties and cannot be read or altered in transit.

...

*(Size: up to 1 page.)*

### 1.5. Technology Definition

*(Detailed diagram with technology choices.)*

*(Diagram should be included both in `.png` format, with adequate width, and also `.drawio` source XML format.)*

...

*(List of choices of specific technologies to use for application and database services, machines and networks, firewall and secure channels, etc.)*  
*(State specific versions to be used.)*  
*(Include hyperlinks to home pages.)*  

...

*(Size: up to 1 page.)*

---

## 2. Prototype

### 2.1. Virtualized Machines and Networks (D1)

...

*(Describe the machines and networks.)*

*(Size: 1/2 page.)*

### 2.2. Application and Database Services (D2)

...

*(Describe the application and database services.)*

*(Size: 1/2 page.)*

### 2.3. Firewalls and Secure Channels (D3)

...

*(Describe permitted communications and secure channels.*)

*(Describe also the cryptographic keys detailing how they are generated, distributed, stored, and validated.)*

*(Size: 1/2 page.)*

### 2.4. Custom Cryptographic Protocol (D4)

*(State the protocol’s security problem, participants, trust assumptions, and initial cryptographic keys.)*

*(Message exchanges.)*

*(Complete example of an actual protocol messages, with illustrative field values.)*

*(Size: up to 2 pages.)*

### 2.5. Demonstration Tests (D5)

...

*(List procedures used to demonstrate that security mechanisms are correct.)*

*(Size: 1/2 page.)*


## 3. Discussion

...

*(Assess how well the final prototype meets the project objective.)*

*(Size: up to 1 page)*

---

**END OF REPORT**

*(The final version of the protocol should be submitted as a PDF.*)

*(For the report body, the font should be no smaller than 11pt, with standard line and character spacing.)*

*(Page size is A4.)*

*(Size restrictions: Cover: 1 page; Design: up to 4 pages; Prototype: up to 4 pages; Discussion: up to 1 page.  
**Total: up to 10 pages.**)*

*(Pages should be numbered with a label like `Page X of Y` or just `X / Y`.)*
