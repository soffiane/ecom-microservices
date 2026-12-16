package com.ecommerce.user.dto;

import com.ecommerce.user.model.UserRole;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserRequest {

    // envoyés à Keycloak à la création (KeycloakAdminService), jamais stockés dans MongoDB ; ignorés au PUT
    @NotBlank(message = "Username is required", groups = OnCreate.class)
    private String username;

    @NotBlank(message = "Password is required", groups = OnCreate.class)
    @ToString.Exclude
    private String password;

    @NotBlank(message = "First name is required")
    private String firstName;

    @NotBlank(message = "Last name is required")
    private String lastName;

    @NotBlank(message = "Email is required")
    @Email(message = "Email is not valid")
    private String email;

    @NotBlank(message = "Phone is required")
    //@Pattern(message = "Phone is not valid", regexp = "^\\+?\\d{10,15}$")
    private String phone;

    //@NotNull(message = "Role is required")
    private UserRole role;

    private AddressDTO address;
}
