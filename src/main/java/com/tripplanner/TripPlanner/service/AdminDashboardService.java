package com.tripplanner.TripPlanner.service;

import com.tripplanner.TripPlanner.dto.*;
import com.tripplanner.TripPlanner.entity.AccessRequest;

import com.tripplanner.TripPlanner.entity.User;
import com.tripplanner.TripPlanner.entity.UserRole;
import com.tripplanner.TripPlanner.repository.AccessRequestRepository;
import com.tripplanner.TripPlanner.repository.FeatureAccessRepository;
import com.tripplanner.TripPlanner.repository.RouteRepository;
import com.tripplanner.TripPlanner.repository.UserRepository;
import com.tripplanner.TripPlanner.security.UserSessionTerminator;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Service for admin dashboard operations
 */
@Service
@RequiredArgsConstructor
public class AdminDashboardService {

    private final UserRepository userRepository;
    private final RouteRepository routeRepository;
    private final FeatureAccessRepository featureAccessRepository;
    private final AccessRequestRepository accessRequestRepository;
    private final AiUsageService aiUsageService;
    private final AiCacheService aiCacheService;
    private final UserDashboardService userDashboardService;
    private final UserSessionTerminator userSessionTerminator;

    /**
     * Get system-wide statistics for admin dashboard
     */
    @Transactional(readOnly = true)
    public AdminStatsDTO getSystemStats() {
        long totalUsers = userRepository.count();
        long activeUsers = userRepository.countByLastLoginAfter(LocalDateTime.now().minusDays(7));
        long newUsersLast24h = userRepository.countByCreatedAtAfter(LocalDateTime.now().minusDays(1));
        long newUsersLast7d = userRepository.countByCreatedAtAfter(LocalDateTime.now().minusDays(7));
        long newUsersLast30d = userRepository.countByCreatedAtAfter(LocalDateTime.now().minusDays(30));
        long totalRoutes = routeRepository.count();
        long totalWaypoints = routeRepository.findAll().stream()
                .mapToLong(r -> r.getWaypoints() != null ? r.getWaypoints().size() : 0)
                .sum();
        long pendingAccessRequests = 0;
        long usersWithRoutePlanner = totalUsers;

        // AI usage statistics
        long aiRequestsLast24h = aiUsageService.getRequestsLast24h();
        long aiRequestsLastMonth = aiUsageService.getRequestsLastMonth();
        long aiUniqueUsersLast24h = aiUsageService.getUniqueUsersLast24h();
        long aiRateLimitHits24h = aiUsageService.getRateLimitHitsLast24h();
        double aiCacheHitRate = aiUsageService.getCacheHitRate();
        double aiErrorRate = aiUsageService.getErrorRate();
        long aiTotalCachedResponses = aiCacheService.getStats() != null ?
                aiCacheService.getStats().getSize() : 0;

        return AdminStatsDTO.builder()
                .totalUsers(totalUsers)
                .activeUsers(activeUsers)
                .newUsersLast24h(newUsersLast24h)
                .newUsersLast7d(newUsersLast7d)
                .newUsersLast30d(newUsersLast30d)
                .totalRoutes(totalRoutes)
                .totalWaypoints(totalWaypoints)
                .pendingAccessRequests(pendingAccessRequests)
                .usersWithRoutePlanner(usersWithRoutePlanner)
                // AI statistics
                .aiRequestsLast24h(aiRequestsLast24h)
                .aiRequestsLastMonth(aiRequestsLastMonth)
                .aiUniqueUsersLast24h(aiUniqueUsersLast24h)
                .aiRateLimitHits24h(aiRateLimitHits24h)
                .aiCacheHitRate(aiCacheHitRate)
                .aiErrorRate(aiErrorRate)
                .aiTotalCachedResponses(aiTotalCachedResponses)
                .build();
    }

    /**
     * Get all users for admin user management
     */
    @Transactional(readOnly = true)
    public List<UserManagementDTO> getAllUsers() {
        List<User> users = userRepository.findAllOrderByCreatedAtDesc();

        return users.stream()
                .map(this::convertToUserManagementDTO)
                .collect(Collectors.toList());
    }

    /**
     * Get user details by ID
     */
    @Transactional(readOnly = true)
    public UserManagementDTO getUserDetails(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found"));
        return convertToUserManagementDTO(user);
    }

    /**
     * Update user role
     */
    @Transactional
    public UserManagementDTO updateUserRole(Long userId, UserRole newRole) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found"));

        if (user.getRole() == newRole) {
            // Nothing changes, so nobody needs to be signed out.
            return convertToUserManagementDTO(user);
        }
        if (user.getRole() == UserRole.ADMIN && userRepository.countByRole(UserRole.ADMIN) <= 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot remove the last admin");
        }

        user.setRole(newRole);
        user = userRepository.save(user);

        // Sessions carry the old role for up to 24h; end them so it applies now.
        userSessionTerminator.endAllSessions(user.getGoogleId());

        return convertToUserManagementDTO(user);
    }


    /**
     * Get all access requests
     */
    @Transactional(readOnly = true)
    public List<AccessRequestDTO> getAllAccessRequests() {
        List<AccessRequest> requests = accessRequestRepository.findAll();
        return requests.stream()
                .map(this::convertToAccessRequestDTO)
                .collect(Collectors.toList());
    }

    /**
     * Get pending access requests
     */
    @Transactional(readOnly = true)
    public List<AccessRequestDTO> getPendingAccessRequests() {
        List<AccessRequest> requests = accessRequestRepository.findByStatusOrderByRequestedAtDesc(
                AccessRequest.RequestStatus.PENDING
        );
        return requests.stream()
                .map(this::convertToAccessRequestDTO)
                .collect(Collectors.toList());
    }


    /**
     * Delete user (admin action)
     */
    @Transactional
    public void deleteUser(Long userId) {
        // Same erasure as self-service deletion, so the two paths can't drift.
        userDashboardService.deleteUserAccount(userId);
    }

    // Helper methods

    private UserManagementDTO convertToUserManagementDTO(User user) {
        long routeCount = routeRepository.countByUserId(user.getId());

        return UserManagementDTO.builder()
                .id(user.getId())
                .email(user.getEmail())
                .name(user.getName())
                .displayName(user.getDisplayName())
                .role(user.getRole())
                .createdAt(user.getCreatedAt())
                .lastLogin(user.getLastLogin())
                .routePlannerAccess(true)
                .routeCount(routeCount)
                .build();
    }

    private AccessRequestDTO convertToAccessRequestDTO(AccessRequest request) {
        return AccessRequestDTO.builder()
                .id(request.getId())
                .userId(request.getUserId())
                .userEmail(request.getUserEmail())
                .userName(request.getUserName())
                .featureName(request.getFeatureName())
                .status(request.getStatus())
                .requestedAt(request.getRequestedAt())
                .processedAt(request.getProcessedAt())
                .processedBy(request.getProcessedBy())
                .build();
    }

    // AI-specific admin methods

    /**
     * Get recent AI usage logs
     */
    @Transactional(readOnly = true)
    public List<AiUsageLogDTO> getRecentAiUsage(int page, int limit) {
        return aiUsageService.getRecentUsage(page, limit).stream()
                .map(this::convertToAiUsageLogDTO)
                .collect(Collectors.toList());
    }

    /**
     * Get top AI users
     */
    @Transactional(readOnly = true)
    public List<AiUserStatsDTO> getTopAiUsers(int limit, int days) {
        List<Object[]> topUsers = aiUsageService.getTopUsers(limit, days);

        return topUsers.stream()
                .map(row -> AiUserStatsDTO.builder()
                        .userId((Long) row[0])
                        .userEmail((String) row[1])
                        .requestCount((Long) row[2])
                        .build())
                .collect(Collectors.toList());
    }

    /**
     * Get AI usage by day
     */
    @Transactional(readOnly = true)
    public List<AiDailyStatsDTO> getAiUsageByDay(int days) {
        List<Object[]> dailyStats = aiUsageService.getDailyStats(days);

        return dailyStats.stream()
                .map(row -> AiDailyStatsDTO.builder()
                        .date(((java.sql.Date) row[0]).toLocalDate())
                        .requestCount((Long) row[1])
                        .build())
                .collect(Collectors.toList());
    }

    /**
     * Clear AI cache (admin action)
     */
    @Transactional
    public void clearAiCache() {
        aiCacheService.evictAll();
    }

    private AiUsageLogDTO convertToAiUsageLogDTO(com.tripplanner.TripPlanner.entity.AiUsageLog log) {
        return AiUsageLogDTO.builder()
                .id(log.getId())
                .userId(log.getUserId())
                .userEmail(log.getUserEmail())
                .ipAddress(log.getIpAddress())
                .prompt(log.getPrompt())
                .promptLength(log.getPromptLength())
                .language(log.getLanguage())
                .responseStatus(log.getResponseStatus())
                .errorMessage(log.getErrorMessage())
                .timestamp(log.getTimestamp())
                .durationMs(log.getDurationMs())
                .build();
    }
}
