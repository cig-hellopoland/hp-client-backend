package pl.hellopoland.bo;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "ticket_provider")
public class TicketProvider {
  public static final String HELLOTICKET = "HELLOTICKET";

  @Id
  @Column(length = 48)
  private String code;

  @Column(name = "display_name", nullable = false, length = 120)
  private String displayName;

  protected TicketProvider() {
  }

  public String getCode() {
    return code;
  }

  public String getDisplayName() {
    return displayName;
  }
}
