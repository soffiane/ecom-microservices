package com.ecommerce.user.service;

import com.ecommerce.user.dto.UserRequest;
import com.ecommerce.user.dto.UserResponse;
import com.ecommerce.user.mapper.AddressMapper;
import com.ecommerce.user.mapper.UserRequestMapper;
import com.ecommerce.user.mapper.UserResponseMapper;
import com.ecommerce.user.model.User;
import com.ecommerce.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private final UserRepository userRepository;
    private final UserResponseMapper userResponseMapper;
    private final UserRequestMapper userRequestMapper;
    private final AddressMapper addressMapper;
    private final KeycloakAdminService keycloakAdminService;

    @Override
    public List<User> findAll() {
        return userRepository.findAll()
                .stream()
                .toList();
    }

    @Override
    public UserResponse addUser(UserRequest userRequest) {
        // Keycloak d'abord : s'il refuse (username déjà pris…), rien n'est enregistré dans MongoDB
        String keycloakUserId = keycloakAdminService.createNewUser(userRequest);
        try {
            User user = userRequestMapper.mapToUserRequest(userRequest);
            user.setKeycloakId(keycloakUserId);
            keycloakAdminService.assignClientRoleToUser("USER", keycloakUserId);
            return userResponseMapper.mapToUserResponse(userRepository.save(user));
        } catch (RuntimeException ex) {
            // compensation : sans elle, le compte Keycloak resterait orphelin et chaque nouvel essai prendrait un 409
            deleteKeycloakUser(keycloakUserId, ex);
            throw ex;
        }
    }

    private void deleteKeycloakUser(String keycloakUserId, RuntimeException cause) {
        try {
            keycloakAdminService.deleteUser(keycloakUserId);
        } catch (RuntimeException deleteEx) {
            log.error("Could not delete orphan Keycloak user {}, delete it manually", keycloakUserId, deleteEx);
            cause.addSuppressed(deleteEx);
        }
    }

    @Override
    public Optional<User> findById(String id) {
        return userRepository.findById(id);
    }

    @Override
    public Optional<User> updateUser(String id, UserRequest user) {
        return userRepository.findById(id)
                .map(existingUser -> {
                    existingUser.setFirstName(user.getFirstName());
                    existingUser.setLastName(user.getLastName());
                    existingUser.setEmail(user.getEmail());
                    existingUser.setPhone(user.getPhone());
                    existingUser.setRole(user.getRole());
                    existingUser.setAddress(addressMapper.mapToAddress(user.getAddress()));
                    return userRepository.save(existingUser);
                });
    }
}
